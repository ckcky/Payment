package com.payment.payment.domain;

import com.payment.common.core.error.BizException;
import com.payment.common.core.error.ErrorCodes;
import com.payment.channel.domain.ChannelOrder;
import com.payment.channel.domain.ChannelOrderStatus;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 支付与支付尝试状态机测试（T023）：状态转换与终态保护。
 */
class PaymentStateMachineTest {

    /**
     * 当前渠道单业务单号（{@code CH}+雪花形态）。
     *
     * <p><b>spec 041 / T16+T20</b>：{@code Payment.start(...)} 的入参由渠道单<b>自增数值 id</b>
     * （{@code 1L}）改为渠道单<b>业务单号</b>——{@code payments} 表不再持有 {@code channel_orders.id}
     * （ADR-0063「跨系统标识一律业务单号」）。状态机语义未变（仍只允许从 {@code PENDING} 出发），
     * 变的只是「指向渠道单」用的标识类型。</p>
     */
    private static final String CHANNEL_NO = "CH-1";

    private static Payment payment() {
        return new Payment("txn-1", "order-1", "user-1", 100, "CNY", "idem-1");
    }

    private static ChannelOrder attempt() {
        return new ChannelOrder("PM-1", "mock", 0, 100, "CNY");
    }

    // ---- Payment ----

    @Test
    void startMovesToProcessing() {
        Payment p = payment();
        p.start(CHANNEL_NO);
        assertThat(p.getStatus()).isEqualTo(PaymentStatus.PROCESSING);
        assertThat(p.getCurrentChannelNo()).isEqualTo(CHANNEL_NO);
    }

    @Test
    void succeedFromProcessing() {
        Payment p = payment();
        p.start(CHANNEL_NO);
        assertThat(p.succeed()).isTrue();
        assertThat(p.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    }

    @Test
    void duplicateSucceedIsIdempotent() {
        Payment p = payment();
        p.start(CHANNEL_NO);
        p.succeed();
        assertThat(p.succeed()).isFalse();
        assertThat(p.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    }

    @Test
    void lateFailCannotOverwriteSuccess() {
        Payment p = payment();
        p.start(CHANNEL_NO);
        p.succeed();
        assertThat(p.fail("late failure")).isFalse();
        assertThat(p.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    }

    @Test
    void failFromProcessing() {
        Payment p = payment();
        p.start(CHANNEL_NO);
        assertThat(p.fail("declined")).isTrue();
        assertThat(p.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(p.getFailureReason()).isEqualTo("declined");
    }

    @Test
    void lateSuccessCannotOverwriteFailure() {
        Payment p = payment();
        p.start(CHANNEL_NO);
        p.fail("declined");
        assertThat(p.succeed()).isFalse();
        assertThat(p.getStatus()).isEqualTo(PaymentStatus.FAILED);
    }

    @Test
    void markUnknownFromProcessing() {
        Payment p = payment();
        p.start(CHANNEL_NO);
        assertThat(p.markUnknown("timeout")).isTrue();
        assertThat(p.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);
    }

    @Test
    void succeedFromUnknownConverges() {
        Payment p = payment();
        p.start(CHANNEL_NO);
        p.markUnknown("timeout");
        assertThat(p.succeed()).isTrue();
        assertThat(p.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    }

    @Test
    void closeFromSucceeded() {
        Payment p = payment();
        p.start(CHANNEL_NO);
        p.succeed();
        p.close();
        assertThat(p.getStatus()).isEqualTo(PaymentStatus.CLOSED);
    }

    @Test
    void closeFromPendingThrows() {
        Payment p = payment();
        assertThatThrownBy(p::close)
                .isInstanceOfSatisfying(BizException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ErrorCodes.STATE_TRANSITION_VIOLATION));
    }

    @Test
    void succeedFromPendingThrows() {
        Payment p = payment();
        assertThatThrownBy(p::succeed)
                .isInstanceOfSatisfying(BizException.class,
                        e -> assertThat(e.getCode()).isEqualTo(ErrorCodes.STATE_TRANSITION_VIOLATION));
    }

    // ---- ChannelOrder ----

    @Test
    void attemptAcceptThenSucceed() {
        ChannelOrder a = attempt();
        assertThat(a.accept("ref-1")).isTrue();
        assertThat(a.succeed()).isTrue();
        assertThat(a.getStatus()).isEqualTo(ChannelOrderStatus.SUCCEEDED);
        assertThat(a.getChannelReference()).isEqualTo("ref-1");
        assertThat(a.getAmountMinor()).isEqualTo(100);
        assertThat(a.getCurrencyCode()).isEqualTo("CNY");
    }

    @Test
    void attemptMarkUnknownThenConverge() {
        ChannelOrder a = attempt();
        assertThat(a.markUnknown("timeout")).isTrue();
        assertThat(a.getStatus()).isEqualTo(ChannelOrderStatus.UNKNOWN);
        assertThat(a.succeed()).isTrue();
        assertThat(a.getStatus()).isEqualTo(ChannelOrderStatus.SUCCEEDED);
    }

    /** 回归（fix）：UNKNOWN 阶段的占位文案不得残留到 SUCCEEDED 尝试行。 */
    @Test
    void attemptSucceedClearsStaleFailureReason() {
        ChannelOrder a = attempt();
        a.markUnknown("mock refund accepted, awaiting async callback");
        assertThat(a.getFailureReason())
                .isEqualTo("mock refund accepted, awaiting async callback");

        assertThat(a.succeed()).isTrue();
        assertThat(a.getStatus()).isEqualTo(ChannelOrderStatus.SUCCEEDED);
        assertThat(a.getFailureReason()).isNull();
    }

    @Test
    void attemptLateFailAfterSuccessIsAbsorbed() {
        ChannelOrder a = attempt();
        a.accept("ref-1");
        a.succeed();
        assertThat(a.fail("late")).isFalse();
        assertThat(a.getStatus()).isEqualTo(ChannelOrderStatus.SUCCEEDED);
    }
}
