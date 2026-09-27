package com.payment.payment.application.refund;

import com.payment.common.dto.channel.ChannelRefundStatus;

/**
 * refund 域 → payment 域的退款尝试收敛端口（fix：channel_orders 的 REFUND 行状态同步）：
 * 退款结果在<b>任一收敛路径</b>（同步受理终态 / 异步渠道回调 / resolve 人工裁定）取得权威终态时，
 * 把 payment 域对应的 REFUND 尝试行（{@code channel_orders.attempt_type=REFUND}）从
 * UNKNOWN/ACCEPTED/PENDING 收敛到 SUCCEEDED/FAILED——与退款单状态同源同路，不留双路径。
 *
 * <p>背景：019 之前尝试行只在渠道调用瞬间落一次状态，异步受理（UNKNOWN）后回调到达时
 * 无人更新，导致演示与对账视角的退款尝试永久停留在 UNKNOWN。</p>
 *
 * <p><b>spec 041 / T17</b>：入参只说 common-dto 的三档结论（{@link ChannelRefundStatus}），
 * 不再携带渠道域内部件 {@code ChannelResult}（ADR-0084 plan §2）。</p>
 */
public interface RefundAttemptSettlementGateway {

    /**
     * 将该支付单的退款尝试收敛到终态。
     *
     * @param paymentNo        所属支付单号（尝试行的归属锚点）
     * @param channelReference 渠道退款流水号（优先精确匹配；resolve 路径可能为 null，回退最近一条未收敛尝试）
     * @param status           渠道三档结论（仅 SUCCESS/FAILURE 有效，UNKNOWN 不收敛）
     * @param reason           失败原因（{@code null} 时取默认文案）
     */
    void convergeToTerminal(String paymentNo, String channelReference,
                            ChannelRefundStatus status, String reason);
}
