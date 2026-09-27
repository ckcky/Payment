package com.payment.payment.application.reliability;

import com.payment.common.core.observability.BusinessMetrics;
import com.payment.common.core.observability.MicrometerBusinessMetrics;
import com.payment.common.core.observability.NoopBusinessMetrics;
import com.payment.common.core.observability.StructuredAuditLogger;
import com.payment.common.core.rpc.TransportCode;
import com.payment.common.dto.channel.ChannelPayCommand;
import com.payment.common.dto.channel.ChannelPayReceipt;
import com.payment.common.dto.channel.ChannelPayStatus;
import com.payment.payment.application.CreatePaymentCommand;
import com.payment.payment.application.PaymentApplicationService;
import com.payment.payment.application.PaymentPersistence;
import com.payment.channel.application.ChannelResult;
import com.payment.channel.application.ChargeRequest;
import com.payment.channel.application.ChargeRetryPolicy;
import com.payment.channel.application.DefaultChannelGateway;
import com.payment.channel.application.PaymentChannel;
import com.payment.channel.application.QueryStatusRequest;
import com.payment.channel.application.RefundRequest;
import com.payment.channel.application.SingleChannelRegistry;
import com.payment.channel.application.port.ChannelGateway;
import com.payment.channel.domain.ChannelOrder;
import com.payment.channel.domain.ChannelOrderErrorType;
import com.payment.channel.domain.ChannelOrderStatus;
import com.payment.channel.infra.config.ChargeRetryProperties;
import com.payment.payment.domain.Payment;
import com.payment.payment.domain.PaymentStatus;
import com.payment.channel.infra.persistence.InMemoryChannelOrderRepository;
import com.payment.payment.infra.InMemoryPaymentRepository;
import com.payment.payment.support.PaymentTestStack;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 有限重试与耗尽测试（spec US3 / FR-005~FR-007 / ADR-0012~0014 修订版）。
 *
 * <p>重试模型自 ADR-0013 修订后为<b>请求内联重试</b>：通信响应码非 {@code SUCCESS} 即在本次请求
 * 线程内退避重放（同一渠道单、幂等键不变），重试期间不落库，最终结果与重试次数一次性写入。
 * 因此本测试不再断言 {@code nextRetryAt} 调度字段，改为断言渠道调用次数与落库的 {@code retryCount}。</p>
 *
 * <h3>spec 041 / T16：重试环的落点从 Payment 侧下沉到渠道网关</h3>
 * <p>重试环原先在 {@code PaymentRetryService}（Payment 侧），现随「外部调用 → 收敛」一并下沉进
 * 渠道网关的模板方法 {@code DefaultChannelGateway#pay}。理由是<b>可重试性只看通信响应码</b>，
 * 而跨域回执 {@link ChannelPayReceipt} 刻意不携带任何响应码，且 {@code UNKNOWN} 同时覆盖
 * 「通信失败（该重试）」与「通信成功但业务无结论（不该重试）」两种相反语义——只有能看见
 * 响应码的渠道域判得了「要不要重放」（见 {@code ChargeRetryPolicy} 的 javadoc）。</p>
 *
 * <p>断言语义因此<b>逐条保留</b>，观察点从「服务返回的 {@code RetryOutcome}」换成
 * 「网关回执 + 渠道单落库事实」：</p>
 * <ul>
 *   <li>{@code outcome.retries()} → {@code channel_orders.retry_count}（收敛时一次性写入，ADR-0013）；</li>
 *   <li>{@code outcome.result().status()/reason()} → {@link ChannelPayReceipt#status()} / {@link ChannelPayReceipt#reason()}；</li>
 *   <li>{@code outcome.result().errorType()} → {@code channel_orders.error_type}（收敛时一并落库）。</li>
 * </ul>
 */
class PaymentRetryTest {

    private static final String PAYMENT_NO = "PM1000000000000001";

    private static final ChannelPayCommand COMMAND =
            ChannelPayCommand.of(PAYMENT_NO, 100L, "CNY", "MOCK");

    /** 可控渠道桩：按队列依次返回预设结果，耗尽后默认返回成功。 */
    private static final class QueueChannel implements PaymentChannel {

        private final List<ChannelResult> scripted = new ArrayList<>();
        private int index;
        private boolean repeatLast;
        int chargeCalls;

        /** 只返回一次；队列耗尽后恢复成功，用于验证「重试后转成功」。 */
        QueueChannel then(ChannelResult result) {
            scripted.add(result);
            return this;
        }

        /** 恒定返回同一结果（队列耗尽后重复最后一个），用于验证「重试耗尽」。 */
        QueueChannel always(ChannelResult result) {
            scripted.add(result);
            repeatLast = true;
            return this;
        }

        @Override
        public String channelCode() {
            return "MOCK";
        }

        @Override
        public ChannelResult charge(ChargeRequest request) {
            chargeCalls++;
            if (repeatLast && !scripted.isEmpty()) {
                return scripted.get(scripted.size() - 1);
            }
            if (index < scripted.size()) {
                return scripted.get(index++);
            }
            return ChannelResult.success("mock-ref-final");
        }

        @Override
        public ChannelResult refund(RefundRequest request) {
            return ChannelResult.businessUnknown("not used");
        }

        @Override
        public ChannelResult queryStatus(QueryStatusRequest request) {
            return ChannelResult.businessUnknown("not used");
        }
    }

    /** 退避压到 1ms 的渠道扣款重试策略；{@code maxAttempts} 含首次调用。 */
    private static ChargeRetryPolicy config(int maxAttempts) {
        ChargeRetryProperties config = new ChargeRetryProperties();
        config.setRetryMaxAttempts(maxAttempts);
        config.setRetryBackoff(List.of(Duration.ofMillis(1), Duration.ofMillis(1), Duration.ofMillis(1)));
        return config;
    }

    private static ChannelGateway gateway(PaymentChannel channel,
                                          InMemoryChannelOrderRepository orders,
                                          ChargeRetryPolicy policy) {
        return gateway(channel, orders, policy, null);
    }

    private static ChannelGateway gateway(PaymentChannel channel,
                                          InMemoryChannelOrderRepository orders,
                                          ChargeRetryPolicy policy,
                                          BusinessMetrics metrics) {
        return new DefaultChannelGateway(
                new SingleChannelRegistry(channel), null, null, orders, policy, metrics);
    }

    /** 渠道单落库事实（ADR-0013：重试不落库，收敛时一次性写入轮次与错误分类）。 */
    private static ChannelOrder persisted(InMemoryChannelOrderRepository orders) {
        return orders.findChannelOrder(PAYMENT_NO).orElseThrow();
    }

    @Test
    void transientFailureIsRetriedInlineAndEventuallySucceeds() {
        QueueChannel channel = new QueueChannel()
                .then(ChannelResult.transportFailure(TransportCode.CONNECTION_ERROR, "network blip"));
        InMemoryChannelOrderRepository orders = new InMemoryChannelOrderRepository();

        ChannelPayReceipt receipt = gateway(channel, orders, config(3)).pay(COMMAND);

        // 首次通信失败 → 内联重放一次后成功：共 2 次渠道调用、1 次重试
        assertThat(channel.chargeCalls).isEqualTo(2);
        assertThat(receipt.status()).isEqualTo(ChannelPayStatus.SUCCESS);
        assertThat(receipt.channelTransactionId()).isEqualTo("mock-ref-final");
        assertThat(persisted(orders).getRetryCount()).isEqualTo(1);
    }

    @Test
    void hardDeclineIsNotRetried() {
        QueueChannel channel = new QueueChannel()
                .always(ChannelResult.businessFailure("ch-ref-2", "insufficient funds"));
        InMemoryChannelOrderRepository orders = new InMemoryChannelOrderRepository();

        ChannelPayReceipt receipt = gateway(channel, orders, config(3)).pay(COMMAND);

        // 业务明确拒绝是结论，不是故障：0 重试（FR-006）
        assertThat(channel.chargeCalls).isEqualTo(1);
        assertThat(receipt.status()).isEqualTo(ChannelPayStatus.FAILURE);
        assertThat(receipt.reason()).isEqualTo("insufficient funds");
        ChannelOrder order = persisted(orders);
        assertThat(order.getRetryCount()).isZero();
        assertThat(order.getErrorType()).isEqualTo(ChannelOrderErrorType.HARD);
    }

    @Test
    void unknownChannelResultIsNotRetried() {
        QueueChannel channel = new QueueChannel().always(ChannelResult.businessUnknown("still processing"));
        InMemoryChannelOrderRepository orders = new InMemoryChannelOrderRepository();

        ChannelPayReceipt receipt = gateway(channel, orders, config(3)).pay(COMMAND);

        // 通信成功但无业务结论：不重试，进 UNKNOWN 由主动查询收敛（ADR-0012）
        assertThat(channel.chargeCalls).isEqualTo(1);
        assertThat(receipt.status()).isEqualTo(ChannelPayStatus.UNKNOWN);
        ChannelOrder order = persisted(orders);
        assertThat(order.getRetryCount()).isZero();
        assertThat(order.getErrorType()).isEqualTo(ChannelOrderErrorType.UNKNOWN);
    }

    @Test
    void exhaustedRetriesBecomeUnknownAndNeverGuessFailure() {
        QueueChannel channel = new QueueChannel()
                .always(ChannelResult.timeout("no response"));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        BusinessMetrics metrics = new MicrometerBusinessMetrics(registry);
        InMemoryChannelOrderRepository orders = new InMemoryChannelOrderRepository();

        ChannelPayReceipt receipt = gateway(channel, orders, config(2), metrics).pay(COMMAND);

        // 上限 2 次（含首次）：共 2 次调用、1 次重试后耗尽
        assertThat(channel.chargeCalls).isEqualTo(2);
        assertThat(receipt.status()).isEqualTo(ChannelPayStatus.UNKNOWN);
        assertThat(receipt.reason()).isEqualTo(DefaultChannelGateway.EXHAUSTED_REASON);
        ChannelOrder order = persisted(orders);
        assertThat(order.getRetryCount()).isEqualTo(1);
        assertThat(order.getErrorType()).isEqualTo(ChannelOrderErrorType.TRANSIENT);
        assertThat(order.getStatus()).isEqualTo(ChannelOrderStatus.UNKNOWN);
        assertThat(registry.get("payment.retry").counter().count()).isEqualTo(1.0);
        assertThat(registry.get("payment.retry_exhausted").counter().count()).isEqualTo(1.0);
    }

    @Test
    void endToEndRetryThenSuccessNotifiesDownstreamExactlyOnce() {
        InMemoryPaymentRepository payments = new InMemoryPaymentRepository();
        InMemoryChannelOrderRepository attempts = new InMemoryChannelOrderRepository();
        QueueChannel channel = new QueueChannel()
                .then(ChannelResult.transportFailure(TransportCode.IO_ERROR, "reset by peer"));
        PaymentTestStack.RecordingOrderGateway order = new PaymentTestStack.RecordingOrderGateway();
        PaymentApplicationService appService = new PaymentApplicationService(payments,
                new PaymentPersistence(payments), order,
                new NoopBusinessMetrics(), new StructuredAuditLogger(),
                gateway(channel, attempts, config(3)));

        Payment payment = appService.createPaymentIntent(
                new CreatePaymentCommand("txn-1", "order-1", "user-1", 100, "CNY", "idem-1", "mock", "M001"));

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(channel.chargeCalls).isEqualTo(2);
        // 重试期间不落库；收敛后重试次数随本次写入一并落库（ADR-0013）
        assertThat(attempts.findByChannelNo(payment.getCurrentChannelNo()).orElseThrow().getRetryCount())
                .isEqualTo(1);
        // 同一渠道单重放：支付成功只推进一次下游，绝不重复履约（ADR-0014 / 最多一次）
        assertThat(order.succeededRequests).hasSize(1);
    }
}
