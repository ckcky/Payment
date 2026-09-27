package com.payment.payment.api.dto;

import com.payment.payment.domain.Payment;
import com.payment.payment.domain.PaymentStatus;

/**
 * 支付响应 DTO。状态用枚举名（String）暴露，避免 API 层与领域枚举耦合。
 *
 * <h3>spec 041 / T19 的两处口径修正</h3>
 * <ul>
 *   <li><b>移除 {@code Long id}</b>：ADR-0084 决策 3 明确「禁止 {@code id}、{@code attemptId}
 *       等数值主键跨 HTTP 或跨域端口出现（ADR-0063）」。改造前本 DTO 把支付单的数据库主键
 *       直接暴露给调用方——这是「跨系统标识用数值 ID」的典型违规。</li>
 *   <li><b>{@code transactionId} → {@code transactionNo}</b>：ADR-0084 决策 3 的契约表把
 *       交易号口径写作 {@code transactionNo}（{@code GET /api/payments?transactionNo=}），
 *       与 ADR-0063「跨系统标识一律业务单号」的 {@code *No} 命名一致。领域字段名不变
 *       （改它会连带改表列名，属另一个决策边界），只在此处做一次命名翻译。</li>
 * </ul>
 */
public record PaymentResponse(String paymentNo, String transactionNo, String orderNo, String userId,
                              long amountMinor, String currencyCode, String status,
                              String failureReason) {

    public static PaymentResponse from(Payment payment) {
        PaymentStatus status = payment.getStatus();
        return new PaymentResponse(
                payment.getPaymentNo(),
                // 领域字段 transactionId 的取值本就是业务单号（如 TX-1），此处只改对外字段名
                payment.getTransactionId(),
                payment.getOrderNo(),
                payment.getUserId(),
                payment.getAmountMinor(),
                payment.getCurrencyCode(),
                status.name(),
                payment.getFailureReason());
    }
}
