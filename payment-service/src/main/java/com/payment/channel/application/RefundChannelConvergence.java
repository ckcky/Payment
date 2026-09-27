package com.payment.channel.application;

import com.payment.channel.domain.ChannelOrder;
import com.payment.channel.domain.ChannelOrderStatus;
import com.payment.common.dto.channel.ChannelRefundStatus;

import java.util.Comparator;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 退款渠道单收敛（spec 041 / T18：从 {@code payment.application.RefundAttemptSettlementService}
 * <b>迁入渠道域</b>）。
 *
 * <h3>为什么它属于渠道域</h3>
 * <p>本类做的事情——「在该支付单的 {@code attempt_type=REFUND} 渠道单里找出本次结果对应的那一行，
 * 把它从 UNKNOWN/ACCEPTED/PENDING 收敛到 SUCCEEDED/FAILED」——<b>全部是渠道单语义</b>：
 * 匹配规则、未收敛态的集合、回填渠道引用的时机，没有一条与资金动作域有关。
 * 改造前它落在 {@code payment.application}，只因为 {@code channel_orders} 曾被当作
 * 「支付单的附属记录」；spec 041 明确渠道单是<b>渠道层的订单</b>，本类随之归位（INV-003）。</p>
 *
 * <h3>背景</h3>
 * <p>019 之前渠道单只在渠道调用瞬间落一次状态，异步受理（UNKNOWN）后回调到达时无人更新，
 * 导致演示与对账视角的退款渠道单永久停留在 UNKNOWN。本类让<b>任一收敛路径</b>
 * （同步受理终态 / 异步渠道回调 / resolve 人工裁定 / 主动查询）在取得权威终态时，
 * 都把对应的 REFUND 渠道单同步收敛——与退款单状态同源同路，不留双路径。</p>
 *
 * <h3>为什么是静态方法 + 显式传 {@link ChannelOrderService}</h3>
 * <p>它不需要任何自己的状态：入参就是「哪个支付单 + 哪条引用 + 什么结论」，
 * 依赖只有一个写入口端口。做成无状态函数后，网关可以就地调用（{@code channelOrderService}
 * 已经是它的字段），既不必新增装配参数，也不必在网关上再挂一个可变字段。</p>
 *
 * <h3>匹配规则</h3>
 * <ul>
 *   <li>优先按 {@code channelReference} <b>精确匹配</b>（受理与推送共用同一渠道流水号）；</li>
 *   <li>精确引用存在但无匹配行时（典型：异步受理时渠道未返回引用，渠道单的
 *       {@code channel_reference} 落 NULL，回调带引用来收敛），若该支付单<b>恰有一条</b>
 *       未收敛（UNKNOWN/ACCEPTED）退款渠道单，回退该行并回填渠道引用
 *       （单一在途退款的归属无歧义）；零条或多条未收敛时<b>不臆测归属</b>（只 WARN）；</li>
 *   <li>引用为空（resolve 路径）回退该支付单<b>最近一条未收敛</b>的退款渠道单。</li>
 * </ul>
 * <p>终态吸收/重复收敛天然幂等。</p>
 */
public final class RefundChannelConvergence {

    private static final Logger log = LoggerFactory.getLogger(RefundChannelConvergence.class);

    private RefundChannelConvergence() {
    }

    /**
     * 将该支付单的退款渠道单收敛到终态。
     *
     * @param channelOrderService 渠道单写入口（唯一写入口，INV-005）
     * @param paymentNo           所属支付单号（渠道单的归属锚点）
     * @param channelReference    渠道退款流水号（优先精确匹配；resolve 路径可能为 {@code null}）
     * @param status              渠道三档结论（仅 SUCCESS/FAILURE 有效，UNKNOWN 不收敛）
     * @param reason              失败原因（{@code null} 时取默认文案）
     */
    public static void converge(ChannelOrderService channelOrderService, String paymentNo,
                                String channelReference, ChannelRefundStatus status, String reason) {
        if (status == ChannelRefundStatus.UNKNOWN) {
            return; // 未取得权威结论，渠道单保持未收敛态
        }
        List<ChannelOrder> refundAttempts = channelOrderService.findByPaymentNo(paymentNo).stream()
                .filter(a -> ChannelOrder.TYPE_REFUND.equals(a.getAttemptType()))
                .toList();
        ChannelOrder target;
        if (channelReference != null) {
            target = refundAttempts.stream()
                    .filter(a -> channelReference.equals(a.getChannelReference()))
                    .findFirst()
                    .orElse(null);
            if (target == null) {
                target = soleUnconverged(refundAttempts, paymentNo, channelReference, status);
                if (target == null) {
                    return; // 无唯一在途，不臆测归属
                }
            }
        } else {
            // resolve 路径无渠道引用：取最近一条未收敛的退款渠道单（按主键 id 最大 = 最后插入）
            target = refundAttempts.stream()
                    .filter(a -> a.getStatus() == ChannelOrderStatus.UNKNOWN
                            || a.getStatus() == ChannelOrderStatus.ACCEPTED)
                    .max(Comparator.comparing(ChannelOrder::getId))
                    .orElse(null);
            if (target == null) {
                log.debug("退款渠道单收敛：无可收敛的未终态行 paymentNo={}", paymentNo);
                return;
            }
        }
        // 回退匹配时先回填渠道引用（终态迁移前，终态行不回填）
        boolean refBackfilled = channelReference != null && target.backfillChannelReference(channelReference);
        boolean changed = switch (status) {
            case SUCCESS -> target.succeed();
            case FAILURE -> target.fail(reason == null ? "channel refund failed" : reason);
            case UNKNOWN -> false;
        };
        if (changed || refBackfilled) {
            // INV-005：写入口唯一——经渠道单服务落库，而非直连仓储。
            channelOrderService.save(target);
            log.info("退款渠道单已收敛 channelNo={} paymentNo={} channelRef={} -> {}",
                    target.getChannelNo(), paymentNo, target.getChannelReference(), target.getStatus());
        } else {
            log.debug("退款渠道单收敛被吸收（终态/重复）channelNo={} status={}",
                    target.getChannelNo(), target.getStatus());
        }
    }

    /**
     * 精确引用匹配落空时的回退：仅当该支付单恰有一条未收敛退款渠道单时 adopt
     * （异步受理无引用的常态）；零条（已收敛过）或多条（归属有歧义）不臆测，返回 {@code null}。
     */
    private static ChannelOrder soleUnconverged(List<ChannelOrder> refundAttempts, String paymentNo,
                                                String channelReference, ChannelRefundStatus targetStatus) {
        List<ChannelOrder> unconverged = refundAttempts.stream()
                .filter(a -> a.getStatus() == ChannelOrderStatus.UNKNOWN
                        || a.getStatus() == ChannelOrderStatus.ACCEPTED)
                .toList();
        if (unconverged.size() == 1) {
            log.info("退款渠道单收敛按唯一在途回退（受理时渠道未返回引用）paymentNo={} channelRef={} channelNo={}",
                    paymentNo, channelReference, unconverged.get(0).getChannelNo());
            return unconverged.get(0);
        }
        log.warn("退款渠道单收敛未找到匹配行且无唯一在途（不臆测归属）paymentNo={} channelRef={} 未收敛数={} targetStatus={}",
                paymentNo, channelReference, unconverged.size(), targetStatus);
        return null;
    }
}
