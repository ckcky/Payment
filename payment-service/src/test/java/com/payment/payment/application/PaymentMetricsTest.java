package com.payment.payment.application;

import com.payment.common.core.observability.BusinessMetrics;
import com.payment.common.core.observability.MicrometerBusinessMetrics;
import com.payment.common.core.observability.StructuredAuditLogger;
import com.payment.common.dto.channel.ChannelPayStatus;
import com.payment.channel.application.DefaultChannelGateway;
import com.payment.channel.application.SingleChannelRegistry;
import com.payment.channel.application.port.ChannelGateway;
import com.payment.payment.application.PaymentPersistence;
import com.payment.payment.domain.Payment;
import com.payment.payment.domain.PaymentStatus;
import com.payment.channel.infra.persistence.InMemoryChannelOrderRepository;
import com.payment.payment.infra.InMemoryPaymentRepository;
import com.payment.channel.infra.plugins.mock.MockChannelAdapter;
import com.payment.payment.support.PaymentTestStack;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 支付业务指标落地测试（T072）：用 Micrometer 真实落盘并断言计数器/计时器增长。
 */
class PaymentMetricsTest {

    private final InMemoryPaymentRepository payments = new InMemoryPaymentRepository();
    private final InMemoryChannelOrderRepository attempts = new InMemoryChannelOrderRepository();
    private final PaymentTestStack.RecordingOrderGateway order =
            new PaymentTestStack.RecordingOrderGateway();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final BusinessMetrics metrics = new MicrometerBusinessMetrics(registry);
    private final StructuredAuditLogger audit = new StructuredAuditLogger();

    private PaymentApplicationService appService(MockChannelAdapter channel) {
        // spec 041 / T16：扣款（开渠道单 / 内联重试 / 收敛）收进网关模板方法。
        ChannelGateway gateway = new DefaultChannelGateway(
                new SingleChannelRegistry(channel), null, null, attempts,
                PaymentTestStack.fastRetryPolicy());
        return new PaymentApplicationService(payments, new PaymentPersistence(payments),
                order, metrics, audit, gateway);
    }

    /** 回调 / 收敛路径的渠道网关门面（spec 041 / T17）：无注册表，收敛只需渠道单服务。 */
    private ChannelGateway gateway() {
        return new DefaultChannelGateway(null, null, null, attempts, PaymentTestStack.fastRetryPolicy());
    }

    private CreatePaymentCommand command(String idempotencyKey) {
        return new CreatePaymentCommand("txn-1", "order-1", "user-1", 100, "CNY", idempotencyKey, "mock", "M001");
    }

    @Test
    void createSuccessIncrementsCreatedAndSucceeded() {
        Payment payment = appService(new MockChannelAdapter()).createPaymentIntent(command("k1"));

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(registry.get("payment.initiated").counter().count()).isEqualTo(1.0);
        assertThat(registry.get("payment.succeeded").counter().count()).isEqualTo(1.0);
    }

    @Test
    void createFailureIncrementsFailed() {
        Payment payment = appService(new MockChannelAdapter(MockChannelAdapter.Scenario.FAILURE))
                .createPaymentIntent(command("k1"));

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(registry.get("payment.failed").counter().count()).isEqualTo(1.0);
    }

    @Test
    void createTimeoutIncrementsUnknown() {
        Payment payment = appService(new MockChannelAdapter(MockChannelAdapter.Scenario.TIMEOUT))
                .createPaymentIntent(command("k1"));

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(registry.get("payment.unknown").counter().count()).isEqualTo(1.0);
    }

    @Test
    void duplicateCallbackIncrementsDuplicateCounter() {
        Payment payment = appService(new MockChannelAdapter()).createPaymentIntent(command("k1"));

        PaymentResultProcessor processor = new PaymentResultProcessor(payments, gateway(), order);
        PaymentCallbackService callback = new PaymentCallbackService(processor, payments, metrics, audit);

        boolean changed = callback.handleCallback(payment.getPaymentNo(), ChannelPayStatus.SUCCESS, "late-ref", null);

        assertThat(changed).isFalse();
        assertThat(registry.get("payment.duplicate_callback").counter().count()).isEqualTo(1.0);
    }

    @Test
    void unknownResolutionRecordsSucceededAndDuration() {
        Payment payment = appService(new MockChannelAdapter(MockChannelAdapter.Scenario.TIMEOUT))
                .createPaymentIntent(command("k1"));
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);

        PaymentResultProcessor processor = new PaymentResultProcessor(payments, gateway(), order);
        PaymentUnknownResolutionService resolution =
                new PaymentUnknownResolutionService(payments, processor, metrics, audit);

        Payment resolved = resolution.resolve(payment.getPaymentNo(), ChannelPayStatus.SUCCESS, "authoritative", null);

        assertThat(resolved.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(registry.get("payment.succeeded").counter().count()).isEqualTo(1.0);
        assertThat(registry.get("payment.unknown.duration").timer().count()).isEqualTo(1);
    }
}
