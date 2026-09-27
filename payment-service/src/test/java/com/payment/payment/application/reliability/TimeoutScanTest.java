package com.payment.payment.application.reliability;

import com.payment.common.core.observability.NoopBusinessMetrics;
import com.payment.payment.domain.Payment;
import com.payment.channel.domain.ChannelOrder;
import com.payment.channel.domain.ChannelOrderStatus;
import com.payment.payment.domain.PaymentStatus;
import com.payment.channel.infra.persistence.InMemoryChannelOrderRepository;
import com.payment.payment.infra.InMemoryPaymentRepository;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 超时收敛测试（spec US1 / FR-001/FR-002 / ADR-0004）：
 * PROCESSING 超阈值 → UNKNOWN（原因 TIMEOUT），且不触发成功回写（订单保持待支付）。
 */
class TimeoutScanTest {

    private TimeoutScanner scanner(TimeoutScannerHarness h, ReliabilityConfig cfg) {
        // spec 041 / T18：渠道单事实经门面回带（INV-003：Payment 不读 ChannelOrder）
        return new TimeoutScanner(h.payments,
                com.payment.payment.support.PaymentTestStack.gatewayOver(h.attempts),
                new NoopBusinessMetrics(), cfg);
    }

    private static final class TimeoutScannerHarness {
        final InMemoryPaymentRepository payments = new InMemoryPaymentRepository();
        final InMemoryChannelOrderRepository attempts = new InMemoryChannelOrderRepository();
    }

    /**
     * spec 041 / T16+T20：支付单记的是渠道单**业务单号**（{@code CH}+雪花），不再是
     * {@code channel_orders.id}。故入参由 attempt id 改为 {@code channelNo}，
     * 调用方先造渠道单、再取它的 channelNo 重建支付单。
     */
    private Payment processingPayment(long pid, String channelNo) {
        return Payment.rehydrate(pid, "PM-" + pid, "txn-" + pid, "order-" + pid, "user-1",
                100, "CNY", "idem-" + pid, PaymentStatus.PROCESSING, channelNo, null, 0, null, 0, 1, "M001");
    }

    private ChannelOrder attempt(long aid, long pid, Instant requestedAt) {
        return ChannelOrder.rehydrate(aid, "PM-" + pid, "mock", 0,
                requestedAt, null, null, ChannelOrderStatus.PENDING, null, null, 0, 0L, "CNY");
    }

    @Test
    void processingBeyondThresholdBecomesUnknown() {
        ReliabilityConfig cfg = new ReliabilityConfig();
        cfg.setTimeout(Duration.ofSeconds(30));
        TimeoutScannerHarness h = new TimeoutScannerHarness();
        ChannelOrder order = h.attempts.save(attempt(10L, 1L, Instant.now().minusSeconds(120)));
        h.payments.save(processingPayment(1L, order.getChannelNo()));

        int n = scanner(h, cfg).scan(Instant.now());

        assertThat(n).isEqualTo(1);
        Payment reloaded = h.payments.findById(1L).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
        assertThat(reloaded.getFailureReason()).isEqualTo("TIMEOUT");
    }

    @Test
    void recentProcessingIsNotTimedOut() {
        ReliabilityConfig cfg = new ReliabilityConfig();
        cfg.setTimeout(Duration.ofSeconds(30));
        TimeoutScannerHarness h = new TimeoutScannerHarness();
        ChannelOrder order = h.attempts.save(attempt(30L, 3L, Instant.now().minusSeconds(5)));
        h.payments.save(processingPayment(3L, order.getChannelNo()));

        int n = scanner(h, cfg).scan(Instant.now());

        assertThat(n).isEqualTo(0);
        assertThat(h.payments.findById(3L).orElseThrow().getStatus()).isEqualTo(PaymentStatus.PROCESSING);
    }

    @Test
    void nonProcessingPaymentIsSkipped() {
        ReliabilityConfig cfg = new ReliabilityConfig();
        cfg.setTimeout(Duration.ofSeconds(30));
        TimeoutScannerHarness h = new TimeoutScannerHarness();
        ChannelOrder order = h.attempts.save(attempt(20L, 2L, Instant.now().minusSeconds(120)));
        h.payments.save(Payment.rehydrate(2L, "PM-2", "txn-2", "order-2", "user-1",
                100, "CNY", "idem-2", PaymentStatus.SUCCEEDED, order.getChannelNo(), null, 0, null, 0, 1, "M001"));

        int n = scanner(h, cfg).scan(Instant.now());

        assertThat(n).isEqualTo(0);
        assertThat(h.payments.findById(2L).orElseThrow().getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    }

    @Test
    void secondScanIsIdempotent() {
        ReliabilityConfig cfg = new ReliabilityConfig();
        cfg.setTimeout(Duration.ofSeconds(30));
        TimeoutScannerHarness h = new TimeoutScannerHarness();
        ChannelOrder order = h.attempts.save(attempt(40L, 4L, Instant.now().minusSeconds(120)));
        h.payments.save(processingPayment(4L, order.getChannelNo()));

        int first = scanner(h, cfg).scan(Instant.now());
        int second = scanner(h, cfg).scan(Instant.now());

        assertThat(first).isEqualTo(1);
        assertThat(second).isEqualTo(0);
        assertThat(h.payments.findById(4L).orElseThrow().getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
    }
}
