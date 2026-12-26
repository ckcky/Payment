package com.payment.payment.api;

import com.payment.payment.api.dto.PaymentFactResponse;
import com.payment.payment.api.dto.RefundFactResponse;
import com.payment.payment.application.PaymentFactsService;
import com.payment.payment.application.refund.RefundFactsService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 对账事实查询接口（spec 041 / T19：由 {@code ReconciliationFactsController} 与
 * {@code RefundController#confirmedFacts} 合一，迁移映射 §2.1 #5）。
 *
 * <p>向 reconciliation-service 暴露平台侧已确认的支付与退款事实。两类事实的<b>数据源不同</b>
 * （{@code payments} vs {@code refunds}），但<b>契约形状同源</b>（同一 period 过滤口径、
 * 同一「已确认」判据），故合为一个 Controller、两个端点——不是「为了少一个类」，
 * 而是让「平台事实」这个概念只有一个入口。</p>
 *
 * <h3>路径变更（ADR-0084 决策 3）</h3>
 * <ul>
 *   <li>支付事实 {@code /internal/payments/confirmed-facts} —— <b>保留不变</b>；</li>
 *   <li>退款事实 {@code /internal/payments/refunds/confirmed-facts}
 *       → <b>{@code /internal/refunds/confirmed-facts}</b>。
 *       旧路径把「退款事实」挂在 {@code /internal/payments/} 之下，等于让调用方从支付前缀里
 *       猜退款的位置；退款是自己的资源，故提升到与 payments 平级。</li>
 * </ul>
 *
 * <p>spec 032 / H-032-1：支持可选 {@code period} 查询参数（YYYY-MM-DD，按创建日期过滤；
 * 缺省全量，保留兼容窗口）。</p>
 */
@RestController
public class FactsController {

    private final PaymentFactsService paymentFactsService;
    private final RefundFactsService refundFactsService;

    public FactsController(PaymentFactsService paymentFactsService,
                           RefundFactsService refundFactsService) {
        this.paymentFactsService = paymentFactsService;
        this.refundFactsService = refundFactsService;
    }

    /** 已确认的支付事实。 */
    @GetMapping("/internal/payments/confirmed-facts")
    public List<PaymentFactResponse> paymentFacts(@RequestParam(required = false) String period) {
        return paymentFactsService.confirmedFacts(period);
    }

    /** 已确认的退款事实（spec 041 / T19：路径从支付前缀下提升为平级资源）。 */
    @GetMapping("/internal/refunds/confirmed-facts")
    public List<RefundFactResponse> refundFacts(@RequestParam(required = false) String period) {
        return refundFactsService.confirmedFacts(period);
    }
}
