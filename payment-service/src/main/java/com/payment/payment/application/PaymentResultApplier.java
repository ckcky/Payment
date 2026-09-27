package com.payment.payment.application;

import com.payment.common.dto.channel.ChannelPayStatus;
import com.payment.common.dto.rpc.PaymentSucceededRequest;
import com.payment.payment.domain.Payment;
import com.payment.payment.domain.PaymentStatus;

/**
 * 把渠道结果应用到 <b>payment 聚合</b> 状态机（Feature 028 / FR-004，ADR-0072）。
 *
 * <p><b>本类只管 payment 侧</b>：渠道层负责渠道单的收敛
 * （见 {@code ChannelOrderService#converge}），payment 层负责 {@code payment} 的状态迁移，
 * 两者由调用方在同一事务内协调（INV-5）。Feature 028 前，一个
 * {@code apply(Payment, ChannelOrder, ChannelResult)} 方法同时推进两个聚合（spec §1.2 S2）
 * ——现在拆开，职责各归其层。</p>
 *
 * <h3>spec 041 / T17：入参一律是跨域三档结论</h3>
 * <p>本类原先还持有一对 {@code ChannelResult} 重载（渠道域内部件）。T17 把<b>回调与人工收敛</b>
 * 路径也迁到 {@link ChannelPayStatus} 后，那一对重载再无调用方，已删除——Payment 域因此
 * <b>完全不出现</b> {@code ChannelResult}（ADR-0084 plan §2）。三档结论与
 * {@code ChannelResult.Status} 同名同序，映射逐字等价，不存在行为差异。</p>
 *
 * <p>返回 {@code true} 表示「支付发生了真正的状态迁移」，调用方据此触发一次履约 RPC；
 * 终态冲突/重复回调由状态机吸收（返回 {@code false}），保证「最多一次」业务效果。</p>
 */
final class PaymentResultApplier {

    private PaymentResultApplier() {
    }

    /**
     * 仅推进 payment 聚合（渠道单侧已由渠道层收敛，FR-004）。
     *
     * <p><b>调用顺序约束</b>：调用方 MUST 先收敛渠道单、再调用本方法（与拆分前一致），
     * 以保证乐观锁版本号与幂等重放断言不变（plan §B4 风险点）。</p>
     */
    static boolean applyPayment(Payment payment, ChannelPayStatus status, String reason) {
        return switch (status) {
            case SUCCESS -> payment.succeed();
            case FAILURE -> payment.fail(reason);
            case UNKNOWN -> payment.markUnknown(reason);
        };
    }

    static PaymentSucceededRequest toSucceededRequest(Payment payment) {
        return toSucceededRequest(payment, false);
    }

    /**
     * 带 late 标记的构造（spec 034 / T18，C-23）：CLOSED 上的迟到成功通知 order 追回时
     * 置 {@code late=true}，order 既有 ORDER_NOT_PAYABLE surplus 分支吸收。
     */
    static PaymentSucceededRequest toSucceededRequest(Payment payment, boolean late) {
        // payment 侧不持有订单明细，按约定传空 items（由 order 层富化，FR-005 / ADR-0066）
        return PaymentSucceededRequest.withoutItems(payment.getPaymentNo(), payment.getOrderNo(),
                payment.getTransactionId(), payment.getUserId(),
                payment.getAmountMinor(), payment.getCurrencyCode()).withLate(late);
    }

    /** 渠道三档结论 → 支付终态（调用方据此记录审计与指标）。 */
    static PaymentStatus terminalStatusOf(ChannelPayStatus status) {
        return switch (status) {
            case SUCCESS -> PaymentStatus.SUCCEEDED;
            case FAILURE -> PaymentStatus.FAILED;
            case UNKNOWN -> PaymentStatus.UNKNOWN;
        };
    }
}
