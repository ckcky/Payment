package com.payment.common.dto.channel;

import com.payment.common.core.dye.DyeMode;

import java.time.Instant;

/**
 * 反向路径的调用目标（spec 041 / T18，FR-003 / INV-005 / INV-006 / INV-007）。
 *
 * <h3>它是什么</h3>
 * <p>「这笔资金动作当初走的是哪个渠道、哪条渠道单、渠道侧认哪个流水号、当时是哪种模态」
 * ——四个事实<b>同源</b>取自同一条渠道单行。Payment 侧发起退款 / 主动查询 / 超时收敛时，
 * 需要的正是这四个量，而不是渠道单聚合本身。</p>
 *
 * <h3>为什么它是 common-dto 而不是让 Payment 读渠道单</h3>
 * <p>ADR-0084 plan §2 / INV-003：Payment <b>MUST NOT</b> 读写 {@code ChannelOrder}。
 * 渠道单是渠道域的聚合，它的载入与筛选规则（哪些行算「生效」、多条时取哪一条）是
 * <b>渠道单语义</b>，不是资金动作语义。把筛选结果压成这个中性 record，
 * 「Payment 能拿到的渠道事实」就有了编译期可判定的边界。</p>
 *
 * <h3>为什么 {@code mode} 出现在这里（而不是让 Payment 自己判定）</h3>
 * <p>反向路径没有入站 HTTP 请求，染色 ThreadLocal 为空，必须用<b>落库的模态</b>包裹渠道调用
 * ——不包裹的话沙箱支付单的退款会退化成走 mock 渠道，<b>原渠道的钱根本没退</b>
 * （spec 030 / FR-153）。而「模态怎么判定」是渠道域的知识，故随事实一并回带。</p>
 *
 * <h3>为什么 {@code requestedAt} 出现在这里</h3>
 * <p>超时收敛（{@code TimeoutScanner}）要判断「本次渠道交互发起得够不够久」，
 * 它需要的就是这一个时间点。为它单独开一个方法只会让门面更碎。</p>
 *
 * <h3>不得出现数值主键</h3>
 * <p>{@code channel_orders.id} 是数据库自增主键，跨域携带它违反 ADR-0063（历史已踩过
 * C-12 / S21 事故）。本契约只带业务单号 {@code channelNo}。</p>
 *
 * @param channelNo        渠道网关业务单号（{@code CH} + 雪花，<b>必填</b>）
 * @param paymentNo        所属支付单号（{@code PM} + 雪花，<b>必填</b>）
 * @param channelCode      渠道编号（<b>必填</b>；精确寻址，禁止重新路由：INV-006）
 * @param channelReference 渠道交易号（可为 {@code null}：渠道尚未回带流水号）
 * @param requestedAt      本次渠道交互的发起时间（可为 {@code null}：坏数据/存量行）
 * @param mode             该次交互的落库模态（非 {@code null}；不可读时按 {@link DyeMode#MOCK}）
 */
public record ChannelTarget(String channelNo, String paymentNo, String channelCode,
                            String channelReference, Instant requestedAt, DyeMode mode) {

    public ChannelTarget {
        requireText(channelNo, "channelNo");
        requireText(paymentNo, "paymentNo");
        requireText(channelCode, "channelCode");
        if (mode == null) {
            mode = DyeMode.MOCK;
        }
    }

    /** 极简形态：只给定位与渠道码，其余一律 {@code null} / 默认模态。 */
    public static ChannelTarget of(String channelNo, String paymentNo, String channelCode) {
        return new ChannelTarget(channelNo, paymentNo, channelCode, null, null, DyeMode.MOCK);
    }

    /** 是否已回带渠道交易号（跨域标识 MUST 为业务单号且非空，INV-004 / ADR-0063）。 */
    public boolean hasChannelReference() {
        return channelReference != null && !channelReference.isBlank();
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("channel target field must be non-blank: " + field);
        }
    }
}
