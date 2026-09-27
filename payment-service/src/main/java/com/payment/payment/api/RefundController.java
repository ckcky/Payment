package com.payment.payment.api;

import com.payment.common.dto.rpc.RefundCommandRequest;
import com.payment.common.dto.rpc.RefundCommandResponse;
import com.payment.payment.api.dto.CreateRefundRequest;
import com.payment.payment.application.PaymentAutoRefundService;
import com.payment.payment.application.refund.CreateRefundCommand;
import com.payment.payment.application.refund.RefundApplicationService;
import com.payment.payment.application.refund.RefundRpcCallbackService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 退款领域对外 REST 接口（spec 041 / T19：由 3 个 Controller 合一）。
 *
 * <h3>本类吸收了什么</h3>
 * <ul>
 *   <li>{@code PaymentRefundCommandController}（{@code POST /internal/payments/refund-command}）
 *       —— 迁移映射 §2.1 #2「并入 {@code RefundController}」，<b>路径与契约零变化</b>
 *       （ADR-0084 决策 3 未把它列入变更组；spec 040 FR-012 / NG2 明确「保留不动」）。</li>
 *   <li>{@code RefundRpcController}（{@code /internal/payments/query-amount}、
 *       {@code /refund-attempt}）—— spec 040 FR-014/FR-015 定案<b>删除</b>（B1/B2：全仓零调用方），
 *       故不并入，见 T19d。</li>
 * </ul>
 *
 * <h3>为什么不再有类级 {@code @RequestMapping}</h3>
 * <p>本类同时承载三组前缀：{@code /api/payments/{paymentNo}/refunds}、
 * {@code /api/refunds/**}、{@code /internal/payments/refund-command}。
 * Spring 会把类级前缀与方法路径<b>拼接</b>，任何类级前缀都会让其中两组写不出目标路径，
 * 故每个方法自带完整路径。这不改变任何契约，只是让「一个 Controller = 一组退款端点」成立。</p>
 *
 * <h3>职责边界（FR-009 / SC-009）</h3>
 * <p>每个请求只委托<b>一个</b>应用服务方法，本类不做业务判断、不读仓储。</p>
 */
@RestController
public class RefundController {

    private final RefundApplicationService applicationService;
    private final RefundRpcCallbackService callbackService;
    private final PaymentAutoRefundService autoRefundService;

    public RefundController(RefundApplicationService applicationService,
                            RefundRpcCallbackService callbackService,
                            PaymentAutoRefundService autoRefundService) {
        this.applicationService = applicationService;
        this.callbackService = callbackService;
        this.autoRefundService = autoRefundService;
    }

    /**
     * 通用退款创建（spec 040 FR-010 / spec 041 plan §3）。
     *
     * <p>面向<b>无交易上下文</b>的普通退款：支付单号取自路径（ADR-0063 业务单号寻址），
     * 幂等键取 body 的 {@code idempotencyKey}。落在既有
     * {@link RefundApplicationService#createRefund}，<b>不新增应用服务、不改领域逻辑</b>。</p>
     *
     * <p>与下方 {@code /internal/payments/refund-command} <b>不合并</b>：后者承载 ADR-0067 的
     * TXRF/PMRF 双层互记语义（{@code transactionRefundNo} 必带），合并需改 ADR-0067
     * （spec 040 NG2，属人类决策边界）。</p>
     */
    @PostMapping("/api/payments/{paymentNo}/refunds")
    @ResponseStatus(HttpStatus.CREATED)
    public RefundResponse createRefund(@PathVariable String paymentNo,
                                       @Valid @RequestBody CreateRefundRequest request) {
        return RefundResponse.from(applicationService.createRefund(new CreateRefundCommand(
                request.orderNo(), paymentNo, request.userId(), request.amountMinor(),
                request.currencyCode(), request.reason(), request.idempotencyKey(), List.of())));
    }

    // ADR-0063：查询与收敛端点一律用业务单号 refundNo（PMRF）寻址，数值主键不出服务边界。
    @GetMapping("/api/refunds/{refundNo}")
    public RefundResponse getRefund(@PathVariable String refundNo) {
        return RefundResponse.from(applicationService.getRefund(refundNo));
    }

    @PostMapping("/api/refunds/{refundNo}/resolve")
    public RefundResponse resolveRefund(@PathVariable String refundNo, @RequestBody ResolveRefundRequest request) {
        return RefundResponse.from(callbackService.resolveRefund(refundNo, request.status()));
    }

    // spec 041 / T12：渠道异步退款回调端点（原 POST /internal/payments/refunds/{refundNo}/channel-callback）
    // 已删除。外部渠道的退款回调统一由渠道域唯一入口 POST /callbacks/channels/{channelCode} 接收
    // （渠道插件解析报文 → PaymentResultPort#onChannelRefundResult，FR-005/FR-006）；
    // mock 族的进程内异步推送不经 HTTP，直接调同一端口。两条路都收敛到同一个退款收敛编排，
    // 「同一件事两条路」的歧义就此消除。

    /**
     * 自动退款命令入口（Feature 016 / ADR-0054 / spec 040 FR-012）：order transaction 层判定
     * surplus 后，以 {@code transactionNo + paymentNo} 调用本端点发起自动退款；payment 仅作执行方。
     *
     * <p><b>路径与契约零变化</b>（B3）：它承载 ADR-0067 的 TXRF/PMRF 双层互记，
     * 与上面的通用退款端点语义不同，不合并。</p>
     */
    @PostMapping("/internal/payments/refund-command")
    public RefundCommandResponse refundCommand(@RequestBody RefundCommandRequest request) {
        return autoRefundService.refundByOrder(request);
    }
}
