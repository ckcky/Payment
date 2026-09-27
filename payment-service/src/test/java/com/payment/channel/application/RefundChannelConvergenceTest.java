package com.payment.channel.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.payment.common.dto.channel.ChannelRefundStatus;
import com.payment.channel.domain.ChannelOrder;
import com.payment.channel.domain.ChannelOrderStatus;
import com.payment.channel.infra.persistence.InMemoryChannelOrderRepository;
import org.junit.jupiter.api.Test;

/**
 * 退款渠道单收敛测试（spec 041 / T18：随 {@code RefundAttemptSettlementService} 从
 * {@code payment.application} 迁入渠道域）。纯 JUnit，无 Spring 上下文。
 *
 * <p>判据（fix：UNKNOWN 渠道单随权威结果收敛，不再永久滞留）：</p>
 * <ol>
 *   <li>按渠道引用精确匹配 → 终态收敛；</li>
 *   <li>无引用（resolve 路径）→ 回退最近一条未收敛行；</li>
 *   <li>引用落空但恰有一条在途 → adopt 并回填引用；多条在途 → 不臆测归属；</li>
 *   <li>UNKNOWN 结论不收敛；重复收敛被终态吸收；PAYMENT 类型行不受影响。</li>
 * </ol>
 */
class RefundChannelConvergenceTest {

    /** 内存仓储同时实现 {@code ChannelOrderService}（写入口），故可直接作收敛的落库端口。 */
    private final InMemoryChannelOrderRepository attempts = new InMemoryChannelOrderRepository();

    /**
     * 收敛入口（spec 041 / T18：原 {@code RefundAttemptSettlementService#convergeRefundAttempt}）。
     *
     * <p>断言语义与改造前逐条一致，只换调用形态——逻辑已从 {@code payment.application}
     * 迁入渠道域（它 100% 是渠道单的匹配与收敛语义）。</p>
     */
    private void converge(String paymentNo, String channelReference,
                          ChannelRefundStatus status, String reason) {
        RefundChannelConvergence.converge(attempts, paymentNo, channelReference, status, reason);
    }

    private ChannelOrder unknownRefundAttempt(String paymentNo, String channelReference) {
        ChannelOrder attempt = ChannelOrder.refundAttempt(paymentNo, "mock", 100, "CNY");
        attempt.accept(channelReference);
        attempt.markUnknown("channel refund accepted in-flight");
        return attempts.save(attempt);
    }

    @Test
    void convergeByChannelReferenceMovesUnknownAttemptToSucceeded() {
        unknownRefundAttempt("PM-1", "mock-refund-ref-1");

        converge("PM-1", "mock-refund-ref-1", ChannelRefundStatus.SUCCESS, null);

        assertThat(attempts.findByPaymentNo("PM-1").get(0).getStatus())
                .isEqualTo(ChannelOrderStatus.SUCCEEDED);
    }

    @Test
    void convergeByChannelReferenceMovesUnknownAttemptToFailed() {
        unknownRefundAttempt("PM-1", "mock-refund-ref-1");

        converge("PM-1", "mock-refund-ref-1",
                ChannelRefundStatus.FAILURE, "channel declined");

        ChannelOrder attempt = attempts.findByPaymentNo("PM-1").get(0);
        assertThat(attempt.getStatus()).isEqualTo(ChannelOrderStatus.FAILED);
        assertThat(attempt.getFailureReason()).isEqualTo("channel declined");
    }

    @Test
    void convergeWithoutReferenceFallsBackToLatestNonTerminalAttempt() {
        unknownRefundAttempt("PM-1", "mock-refund-ref-1");
        ChannelOrder latest = unknownRefundAttempt("PM-1", "mock-refund-ref-2");

        converge("PM-1", null, ChannelRefundStatus.SUCCESS, null);

        assertThat(latest.getStatus()).isEqualTo(ChannelOrderStatus.SUCCEEDED);
        assertThat(attempts.findByPaymentNo("PM-1").stream()
                .filter(a -> "mock-refund-ref-1".equals(a.getChannelReference()))
                .findFirst().orElseThrow().getStatus())
                .isEqualTo(ChannelOrderStatus.UNKNOWN); // 第一条不受影响
    }

    @Test
    void convergeUnknownOutcomeKeepsAttemptNonTerminal() {
        unknownRefundAttempt("PM-1", "mock-refund-ref-1");

        converge("PM-1", "mock-refund-ref-1", ChannelRefundStatus.UNKNOWN, "still unknown");

        assertThat(attempts.findByPaymentNo("PM-1").get(0).getStatus())
                .isEqualTo(ChannelOrderStatus.UNKNOWN);
    }

    @Test
    void convergeRepeatedResultIsAbsorbedByTerminalState() {
        unknownRefundAttempt("PM-1", "mock-refund-ref-1");

        converge("PM-1", "mock-refund-ref-1", ChannelRefundStatus.SUCCESS, null);
        // 重复回调：终态吸收，状态不变
        converge("PM-1", "mock-refund-ref-1", ChannelRefundStatus.SUCCESS, null);

        assertThat(attempts.findByPaymentNo("PM-1").get(0).getStatus())
                .isEqualTo(ChannelOrderStatus.SUCCEEDED);
    }

    @Test
    void unmatchedReferenceAdoptsSoleUnconvergedAttemptAndBackfillsReference() {
        // 异步受理渠道未返回引用（channel_reference NULL），回调带引用来收敛：
        // 唯一在途退款尝试归属无歧义 → adopt + 回填引用
        unknownRefundAttempt("PM-1", null);

        converge("PM-1", "mock-refund-ref-cb",
                ChannelRefundStatus.FAILURE, "channel declined");

        ChannelOrder attempt = attempts.findByPaymentNo("PM-1").get(0);
        assertThat(attempt.getStatus()).isEqualTo(ChannelOrderStatus.FAILED);
        assertThat(attempt.getFailureReason()).isEqualTo("channel declined");
        assertThat(attempt.getChannelReference()).isEqualTo("mock-refund-ref-cb");
    }

    @Test
    void unmatchedReferenceWithMultipleUnconvergedDoesNotMisattribute() {
        // 多条在途（归属有歧义）：不臆测归属，保持 UNKNOWN
        unknownRefundAttempt("PM-1", "mock-refund-ref-1");
        unknownRefundAttempt("PM-1", null);

        converge("PM-1", "mock-refund-ref-404",
                ChannelRefundStatus.SUCCESS, null);

        assertThat(attempts.findByPaymentNo("PM-1").stream()
                .allMatch(a -> a.getStatus() == ChannelOrderStatus.UNKNOWN))
                .isTrue();
    }

    @Test
    void convergeIgnoresPaymentTypeAttempts() {
        // PAYMENT 尝试行不受退款收敛影响
        ChannelOrder paymentAttempt = new ChannelOrder("PM-1", "mock", 0, 100, "CNY");
        paymentAttempt.accept("mock-pay-ref-1");
        paymentAttempt.markUnknown("pay accepted in-flight");
        attempts.save(paymentAttempt);

        converge("PM-1", "mock-pay-ref-1", ChannelRefundStatus.SUCCESS, null);

        assertThat(attempts.findByPaymentNo("PM-1").get(0).getStatus())
                .isEqualTo(ChannelOrderStatus.UNKNOWN);
    }
}
