package com.payment.payment.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * 通用退款创建请求（spec 040 FR-010 / spec 041 plan §3）。
 *
 * <h3>为什么 body 里没有 {@code paymentNo}</h3>
 * <p>支付单号是寻址身份，走路径变量 {@code POST /api/payments/{paymentNo}/refunds}
 * （ADR-0063：对外寻址一律业务单号）。body 只带<b>业务上下文</b>，同一个字段不在两处出现，
 * 也就不存在「路径与 body 不一致时以谁为准」的歧义。</p>
 *
 * <h3>为什么没有 {@code transactionRefundNo}</h3>
 * <p>本端点面向<b>无交易上下文</b>的普通退款：幂等键 = {@code idempotencyKey}。
 * 承载 ADR-0067 TXRF/PMRF 双层互记的自动退款走
 * {@code POST /internal/payments/refund-command}（spec 040 NG2：不合并）。</p>
 *
 * <p>INV-001：金额只用 {@code long amountMinor} + {@code currencyCode} 成对传递。</p>
 */
public record CreateRefundRequest(
        @NotBlank String orderNo,
        @NotBlank String userId,
        @Positive long amountMinor,
        @NotBlank @Size(min = 3, max = 3) String currencyCode,
        String reason,
        @NotBlank String idempotencyKey) {
}
