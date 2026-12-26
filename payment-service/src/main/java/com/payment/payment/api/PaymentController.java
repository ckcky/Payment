package com.payment.payment.api;

import com.payment.common.dto.rpc.CreatePaymentRequest;
import com.payment.common.dto.rpc.CreatePaymentResponse;
import com.payment.payment.api.dto.PaymentResponse;
import com.payment.payment.api.dto.ResolveRequest;
import com.payment.payment.application.PaymentApplicationService;
import com.payment.payment.application.PaymentUnknownResolutionService;
import com.payment.payment.domain.Payment;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 支付领域对外 REST 接口（spec 041 / T19：路径前缀 {@code /api/payments}）。
 *
 * <h3>职责边界（spec 041 / FR-020 / FR-009 / SC-009）</h3>
 * <p>本类<b>只做三件事</b>：接收请求 → 调用<b>一个</b>应用服务方法 → 把结果转成响应 DTO。
 * 任何业务判断都 MUST NOT 出现在这里——改造前本类自己读 {@code mockCashier.isEnabled()}
 * 决定是否调渠道、自己拼收银台 URL、自己判断 {@code ref} 是数值 id 还是业务单号，
 * 这三处正是本轮要清掉的越界。</p>
 *
 * <h3>为什么寻址拆成「路径变量 + 查询参数」两个方法</h3>
 * <p>ADR-0084 决策 3 定案 {@code GET /api/payments/{paymentNo}} 与
 * {@code GET /api/payments?transactionNo=}。改造前是一个方法收两个可选参数，
 * 于是「两个都不传」与「两个都传且不一致」必须在应用服务里判。拆开后
 * 「按单号寻址」与「按交易号寻址」各占一个方法，Controller 不再做寻址判断。</p>
 */
@RestController
@RequestMapping("/api/payments")
public class PaymentController {

    private final PaymentApplicationService applicationService;
    private final PaymentUnknownResolutionService resolutionService;

    public PaymentController(PaymentApplicationService applicationService,
                             PaymentUnknownResolutionService resolutionService) {
        this.applicationService = applicationService;
        this.resolutionService = resolutionService;
    }

    /**
     * 发起支付（spec 041 / T19：{@code POST /api/payments}）。
     *
     * <p>响应里的 {@code payUrl} 由渠道网关给出（真实渠道凭证或演示收银台），
     * 本类不参与其生成，只做透传。</p>
     */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CreatePaymentResponse pay(@Valid @RequestBody CreatePaymentRequest request) {
        PaymentApplicationService.PayResult result = applicationService.pay(request);
        Payment payment = result.payment();
        return new CreatePaymentResponse(payment.getPaymentNo(), payment.getStatus().name(),
                result.payUrl(), payment.getAttemptSeq(), result.channelCode());
    }

    /** 按支付单号查询（ADR-0063：对外寻址一律业务单号）。 */
    @GetMapping("/{paymentNo}")
    public PaymentResponse byPaymentNo(@PathVariable String paymentNo) {
        return PaymentResponse.from(applicationService.queryPayment(paymentNo, null));
    }

    /**
     * 按交易单号查询（ADR-0084 决策 3：查询参数名 {@code transactionNo}）。
     *
     * <p>一交易多支付单时返回最近一笔（既有应用服务语义，本类不加工）。</p>
     */
    @GetMapping
    public PaymentResponse byTransactionNo(@RequestParam(name = "transactionNo") String transactionNo) {
        return PaymentResponse.from(applicationService.queryPayment(null, transactionNo));
    }

    /** 人工收敛 UNKNOWN（权威裁定，需 {@code X-Admin-Token}）。返回收敛后的支付单。 */
    @PostMapping("/{paymentNo}/resolve")
    public PaymentResponse resolve(@PathVariable String paymentNo, @Valid @RequestBody ResolveRequest request) {
        return PaymentResponse.from(resolutionService.resolve(
                paymentNo, request.toStatus(), request.channelReference(), request.reason()));
    }
}
