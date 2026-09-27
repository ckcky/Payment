package com.payment.payment.application.reliability;

import com.payment.common.core.observability.NoopBusinessMetrics;
import com.payment.payment.application.PaymentResultProcessor;
import com.payment.common.dto.channel.ChannelPayStatus;
import com.payment.payment.domain.Payment;
import com.payment.channel.application.DefaultChannelGateway;
import com.payment.channel.application.port.ChannelGateway;
import com.payment.channel.domain.ChannelOrder;
import com.payment.channel.domain.ChannelOrderStatus;
import com.payment.payment.domain.PaymentStatus;
import com.payment.channel.infra.persistence.InMemoryChannelOrderRepository;
import com.payment.payment.infra.InMemoryPaymentRepository;
import com.payment.payment.support.PaymentTestStack;
import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 终态冲突测试（ADR-0007 / FR-011）：终态吸收一切迟到冲突结果，不覆盖、不重复推进下游。
 *
 * <p>对应 spec Edge Cases「乱序回调」与 ADR-0007「迟到成功不覆盖已失败支付」。</p>
 */
class TerminalConflictTest {

    private final InMemoryPaymentRepository payments = new InMemoryPaymentRepository();
    private final InMemoryChannelOrderRepository attempts = new InMemoryChannelOrderRepository();
    private final PaymentTestStack.RecordingOrderGateway order = new PaymentTestStack.RecordingOrderGateway();
    /**
     * 回调 / 收敛路径的渠道网关门面（spec 041 / T17）：无注册表，收敛只需渠道单服务
     * （{@code InMemoryChannelOrderRepository} 同时实现 {@code ChannelOrderService}）。
     */
    private final ChannelGateway gateway = new DefaultChannelGateway(
            null, null, null, attempts, PaymentTestStack.fastRetryPolicy());
    private final PaymentResultProcessor processor =
            new PaymentResultProcessor(payments, gateway, order);

    private Payment savePayment(long paymentId, long attemptId, PaymentStatus status) {
        // spec 041 / T16+T20：支付单记渠道单**业务单号**，故先造渠道单、再据此重建支付单。
        ChannelOrder order = attempts.save(ChannelOrder.rehydrate(attemptId, "PM-" + paymentId, "mock", 0,
                Instant.now(), null, null, ChannelOrderStatus.ACCEPTED, null, null, 0, 0L, "CNY"));
        Payment payment = Payment.rehydrate(paymentId, "PM-" + paymentId, "txn-" + paymentId, "order-" + paymentId, "user-1",
                100, "CNY", "idem-" + paymentId, status, order.getChannelNo(), null, 0, null, 0, 1, "M001");
        payments.save(payment);
        return payment;
    }

    @Test
    void lateSuccessDoesNotOverwriteFailedPayment() {
        savePayment(1L, 10L, PaymentStatus.FAILED);

        boolean changed = processor.applyAndNotify("PM-1", ChannelPayStatus.SUCCESS, "late-ref", null);

        assertThat(changed).isFalse();
        assertThat(payments.findById(1L).orElseThrow().getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(order.succeededRequests).isEmpty();
        assertThat(order.succeededRequests).isEmpty();
    }

    @Test
    void lateFailureDoesNotOverwriteSucceededPayment() {
        savePayment(2L, 20L, PaymentStatus.SUCCEEDED);

        boolean changed = processor.applyAndNotify("PM-2", ChannelPayStatus.FAILURE, "late-ref", "late decline");

        assertThat(changed).isFalse();
        assertThat(payments.findById(2L).orElseThrow().getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    }

    @Test
    void unknownDoesNotOverwriteTerminalPayment() {
        savePayment(3L, 30L, PaymentStatus.SUCCEEDED);

        boolean changed = processor.applyAndNotify("PM-3", ChannelPayStatus.UNKNOWN, null, "channel glitch");

        assertThat(changed).isFalse();
        assertThat(payments.findById(3L).orElseThrow().getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    }
}
