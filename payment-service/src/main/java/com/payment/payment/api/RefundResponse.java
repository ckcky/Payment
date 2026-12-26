package com.payment.payment.api;

import com.payment.payment.domain.Refund;
import com.payment.payment.domain.RefundStatus;

/**
 * 退款响应 DTO。状态用枚举名（String）暴露，避免 API 层与领域枚举耦合。
 *
 * <p>spec 019（ADR-0067）：{@code transactionRefundNo} 为上层交易退款单（TXRF，双号互记）；
 * 存量手工退款为 {@code null}。</p>
 *
 * <p><b>spec 041 / T19</b>：移除 {@code Long id}——ADR-0084 决策 3 明确「禁止 {@code id}、
 * {@code attemptId} 等数值主键跨 HTTP 或跨域端口出现（ADR-0063）」。对外寻址一律
 * {@code refundNo}（PMRF）。</p>
 */
public record RefundResponse(String refundNo, String transactionRefundNo, String paymentNo,
                             String orderNo, long amountMinor, String currencyCode,
                             String status, String failureReason) {

    public static RefundResponse from(Refund refund) {
        RefundStatus status = refund.getStatus();
        return new RefundResponse(
                refund.getRefundNo(),
                refund.getTransactionRefundNo(),
                refund.getPaymentNo(),
                refund.getOrderNo(),
                refund.getAmountMinor(),
                refund.getCurrencyCode(),
                status.name(),
                refund.getFailureReason());
    }
}
