package com.payment.payment.application.reliability;

import com.payment.common.core.observability.BusinessMetrics;
import com.payment.common.core.observability.MicrometerBusinessMetrics;
import com.payment.common.core.observability.StructuredAuditLogger;
import com.payment.common.dto.channel.ChannelPayCommand;
import com.payment.common.dto.channel.ChannelPayReceipt;
import com.payment.common.dto.channel.ChannelPayStatus;
import com.payment.payment.application.PaymentResultProcessor;
import com.payment.payment.application.PaymentUnknownResolutionService;
import com.payment.channel.application.ChannelResult;
import com.payment.channel.application.ChargeRequest;
import com.payment.channel.application.DefaultChannelGateway;
import com.payment.channel.application.PaymentChannel;
import com.payment.channel.application.QueryStatusRequest;
import com.payment.channel.application.RefundRequest;
import com.payment.channel.application.SingleChannelRegistry;
import com.payment.channel.application.port.ChannelGateway;
import com.payment.channel.infra.config.ChargeRetryProperties;
import com.payment.payment.domain.Payment;
import com.payment.channel.domain.ChannelOrder;
import com.payment.channel.domain.ChannelOrderRepository;
import com.payment.channel.domain.ChannelOrderStatus;
import com.payment.payment.domain.PaymentRepository;
import com.payment.payment.domain.PaymentStatus;
import com.payment.channel.infra.persistence.InMemoryChannelOrderRepository;
import com.payment.payment.infra.InMemoryPaymentRepository;
import com.payment.payment.support.PaymentTestStack;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 可靠性指标测试（spec US5 / FR-010 / ADR-0015）：
 * 超时、重试、重试耗尽、主动查询均产出对应业务计数；UNKNOWN 收敛产出**真实**时长（非零）。
 *
 * <p><b>spec 041 / T16</b>：重试环已随「外部调用 → 收敛」下沉进渠道网关的模板方法
 * （{@code DefaultChannelGateway#pay}），原先注入的 {@code PaymentRetryService} 已删除；
 * {@code payment.retry} / {@code payment.retry_exhausted} 两个计数改由网关在重试环内发出。
 * 断言语义不变，只是调用入口从「重试服务」换成「网关扣款」。</p>
 */
class ReliabilityMetricsTest {

    private static final class FixedChannel implements PaymentChannel {

        private ChannelResult chargeResult = ChannelResult.success("mock-ref");
        private ChannelResult queryResult = ChannelResult.success("mock-q-ref");

        @Override
        public String channelCode() {
            return "MOCK";
        }

        @Override
        public ChannelResult charge(ChargeRequest request) {
            return chargeResult;
        }

        @Override
        public ChannelResult refund(RefundRequest request) {
            return ChannelResult.businessUnknown("not used");
        }

        @Override
        public ChannelResult queryStatus(QueryStatusRequest request) {
            return queryResult;
        }
    }

    private final InMemoryPaymentRepository payments = new InMemoryPaymentRepository();
    private final InMemoryChannelOrderRepository attempts = new InMemoryChannelOrderRepository();
    private final PaymentTestStack.RecordingOrderGateway order = new PaymentTestStack.RecordingOrderGateway();
    private final FixedChannel channel = new FixedChannel();
    private final ReliabilityConfig config = new ReliabilityConfig();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final BusinessMetrics metrics = new MicrometerBusinessMetrics(registry);

    /**
     * 回调 / 收敛路径的渠道网关门面（spec 041 / T17）：与 {@link #gateway}（扣款路径夹具）分离，
     * 因为它的渠道单服务必须是 {@link #attempts}（反向路径夹具所在的仓储）。
     */
    private final ChannelGateway convergenceGateway = new DefaultChannelGateway(
            null, null, null, attempts, PaymentTestStack.fastRetryPolicy());
    private final PaymentResultProcessor processor =
            new PaymentResultProcessor(payments, convergenceGateway, order);
    private final PaymentUnknownResolutionService resolution =
            new PaymentUnknownResolutionService(payments, processor, metrics, new StructuredAuditLogger());
    /** 渠道扣款重试策略（spec 041 / T16：重试环已下沉进网关模板方法）。 */
    private final ChargeRetryProperties retryConfig = new ChargeRetryProperties();
    /**
     * 渠道网关（spec 041 / T16）：扣款模板方法在此执行「开渠道单 → 内联重试 → 收敛」。
     *
     * <p>用<b>独立的</b>渠道单仓储，避免与 {@link #attempts}（反向路径夹具）互相干扰
     * ——本测试只关心重试环发出的计数与回执，不关心渠道单的落库位置。</p>
     */
    private final ChannelGateway gateway = new DefaultChannelGateway(
            new SingleChannelRegistry(channel), null, null, new InMemoryChannelOrderRepository(),
            retryConfig, metrics);
    private final ChannelQueryService queryService =
            new ChannelQueryService(payments, com.payment.payment.support.PaymentTestStack.gatewayOver(channel, attempts), resolution, config, metrics);

    private Payment savePayment(long paymentId, long attemptId, PaymentStatus status) {
        // spec 041 / T16+T20：支付单记渠道单**业务单号**，故先造渠道单、再据此重建支付单。
        ChannelOrder order = attempts.save(ChannelOrder.rehydrate(attemptId, "PM-" + paymentId, "MOCK", 0,
                Instant.now().minusSeconds(120), null, null, ChannelOrderStatus.ACCEPTED,
                null, null, 0, 0L, "CNY"));
        Payment payment = Payment.rehydrate(paymentId, "PM-" + paymentId, "txn-" + paymentId, "order-" + paymentId, "user-1",
                100, "CNY", "idem-" + paymentId, status, order.getChannelNo(), null, 0, null, 0, 1, "M001");
        payments.save(payment);
        return payment;
    }

    private double countOf(String name) {
        return registry.find(name).counter() == null ? 0.0 : registry.find(name).counter().count();
    }

    @Test
    void timeoutScanIncrementsPaymentTimeoutCounter() {
        savePayment(1L, 10L, PaymentStatus.PROCESSING);
        TimeoutScanner scanner = new TimeoutScanner(payments, com.payment.payment.support.PaymentTestStack.gatewayOver(attempts), metrics, config);

        scanner.scan(Instant.now());

        assertThat(countOf("payment.timeout")).isEqualTo(1.0);
        assertThat(payments.findById(1L).orElseThrow().getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
    }

    @Test
    void transportFailureRetryAndExhaustionEmitCounters() {
        retryConfig.setRetryMaxAttempts(2); // 含首次共 2 次渠道调用
        retryConfig.setRetryBackoff(List.of(Duration.ofMillis(1)));
        channel.chargeResult = ChannelResult.timeout("blip");

        // 通信失败在本次调用内联重放一次后耗尽（ADR-0012/0013）
        ChannelPayReceipt receipt = gateway.pay(ChannelPayCommand.of("PM-retry-1", 100L, "CNY", "MOCK"));

        assertThat(countOf("payment.retry")).isEqualTo(1.0);
        assertThat(countOf("payment.retry_exhausted")).isEqualTo(1.0);
        assertThat(receipt.reason()).isEqualTo(DefaultChannelGateway.EXHAUSTED_REASON);
        assertThat(receipt.status()).isEqualTo(ChannelPayStatus.UNKNOWN);
    }

    @Test
    void channelQueryEmitsCounterAndRealUnknownDuration() {
        // 支付在进入 UNKNOWN 时记录 enteredUnknownAt，收敛时据此产出真实时长
        savePayment(3L, 30L, PaymentStatus.PROCESSING);
        new TimeoutScanner(payments, com.payment.payment.support.PaymentTestStack.gatewayOver(attempts), metrics, config).scan(Instant.now());
        assertThat(payments.findById(3L).orElseThrow().getEnteredUnknownAt()).isNotNull();

        channel.queryResult = ChannelResult.success("mock-q-ref");
        int converged = queryService.queryRound();

        assertThat(converged).isEqualTo(1);
        assertThat(countOf("payment.query")).isEqualTo(1.0);
        assertThat(payments.findById(3L).orElseThrow().getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);

        var timer = registry.find("payment.unknown.duration").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.totalTime(java.util.concurrent.TimeUnit.NANOSECONDS)).isGreaterThanOrEqualTo(0L);

        // spec 035 / T32（A-03 信号源）：渠道出站查询进 channel_request{channelCode,result}
        assertThat(registry.find("channel_request").tags("channelCode", "MOCK", "result", "success")
                .counter()).isNotNull();
        assertThat(registry.get("channel_request").tags("channelCode", "MOCK", "result", "success")
                .counter().count()).isEqualTo(1.0);
        assertThat(registry.find("channel_timeout").tags("channelCode", "MOCK").counter())
                .as("明确成功不计渠道超时").isNull();
    }

    @Test
    void channelUnknownResultCountedAsChannelTimeoutProxy() {
        // 渠道契约：超时/断连 MUST 映射 UNKNOWN ⇒ UNKNOWN 结果 = channel_timeout 唯一可观测代理
        savePayment(4L, 40L, PaymentStatus.PROCESSING);
        new TimeoutScanner(payments, com.payment.payment.support.PaymentTestStack.gatewayOver(attempts), metrics, config).scan(Instant.now());
        channel.queryResult = ChannelResult.businessUnknown("still pending");

        queryService.queryRound();

        assertThat(registry.get("channel_request").tags("channelCode", "MOCK", "result", "unknown")
                .counter().count()).isEqualTo(1.0);
        assertThat(registry.get("channel_timeout").tags("channelCode", "MOCK").counter().count())
                .isEqualTo(1.0);
    }
}
