package com.payment.payment.application;

import com.payment.common.core.error.BizException;
import com.payment.common.core.error.ErrorCodes;
import com.payment.common.core.observability.BusinessMetrics;
import com.payment.common.core.observability.StructuredAuditLogger;
import com.payment.common.dto.channel.ChannelRefundCommand;
import com.payment.common.dto.channel.ChannelRefundReceipt;
import com.payment.common.dto.channel.ChannelTarget;
import com.payment.common.dto.rpc.PaymentAmountQueryRequest;
import com.payment.common.dto.rpc.PaymentAmountQueryResponse;
import com.payment.common.dto.rpc.RefundAttemptRequest;
import com.payment.common.dto.rpc.RefundAttemptResponse;
import com.payment.channel.application.port.ChannelGateway;
import com.payment.payment.domain.Payment;
import com.payment.payment.domain.PaymentRepository;
import com.payment.payment.domain.PaymentStatus;
import org.springframework.stereotype.Service;

/**
 * 退款尝试编排（T053）：为 refund-service 提供支付金额查询与渠道退款尝试。
 *
 * <p>只执行「查询事实」与「渠道退款尝试」并回传结果，不决定退款整体状态（退款决策归属 refund-service）。
 * 渠道 UNKNOWN 原样回传，绝不臆断成败。</p>
 *
 * <p><b>反向路径按记录解析（Feature 028 / FR-024 / INV-6）</b>：退款渠道 MUST 取自被退支付单的
 * <b>生效支付渠道</b>（该 {@code payment_no} 下 {@code attempt_type=PAYMENT} 且 {@code SUCCEEDED}
 * 那一行），经 {@link ChannelGateway} 精确解析出渠道实现——<b>绝不调用 Router</b>。
 * 资金安全红线：退款换渠道 = 钱退错地方。</p>
 *
 * <h3>spec 041 / T18：本类不再接触渠道单（INV-003）</h3>
 * <p>改造前本类持有 {@code ChannelOrderRepository} 与 {@code ChannelOrderService}：
 * 自己 {@code findByPaymentNo} 筛「生效支付渠道」、自己读 {@code ChannelOrder#getChannelCode()}、
 * 自己调渠道单服务落退款尝试——那是 <b>Payment 读写 ChannelOrder</b>，违反 INV-003。</p>
 * <p>现在四件事全部经门面：生效渠道事实（{@link ChannelGateway#effectivePayTarget}）、
 * 退款调用（{@link ChannelGateway#refund}）、退款渠道单落库
 * （{@link ChannelGateway#recordRefundChannel}）、模态施加（随事实回带的 {@code mode}）。
 * 本类只说 common-dto 契约，连 {@code ChannelResult} / {@code ChannelOrder} 都不再出现。</p>
 */
@Service
public class PaymentRefundService {

    private final PaymentRepository paymentRepository;
    /**
     * 渠道网关门面（spec 037 / FR-007 / INV-1）：反向路径同样只经门面——按<b>已记录</b>的
     * 渠道码精确解析，门面内部<b>不</b>重新选路（INV-6）。
     */
    private final ChannelGateway channelGateway;
    private final BusinessMetrics metrics;
    private final StructuredAuditLogger auditLogger;

    public PaymentRefundService(PaymentRepository paymentRepository,
                                ChannelGateway channelGateway,
                                BusinessMetrics metrics,
                                StructuredAuditLogger auditLogger) {
        this.paymentRepository = paymentRepository;
        this.channelGateway = channelGateway;
        // 退款业务指标（refund.*）由拥有退款生命周期的 refund-service 记录；支付侧退款尝试
        // 仅是渠道透传（不迁移支付领域状态），故此处只注入、不记录。
        this.metrics = metrics;
        this.auditLogger = auditLogger;
    }

    public PaymentAmountQueryResponse queryAmount(PaymentAmountQueryRequest request) {
        Payment payment = paymentRepository.findByPaymentNo(request.paymentNo())
                .orElseThrow(() -> BizException.of(ErrorCodes.NOT_FOUND, "payment not found: " + request.paymentNo()));
        // spec 031 §9：REFUND 记账事件需 merchantId + 生效渠道码——资格查询顺带带出事实；
        // 宽松解析（无生效渠道不抛），拒绝路径的查询不应因记账槽位缺事实而失败。
        ChannelTarget effective = payment.getStatus() == PaymentStatus.SUCCEEDED
                ? channelGateway.effectivePayTarget(payment.getPaymentNo()).orElse(null) : null;
        return new PaymentAmountQueryResponse(payment.getPaymentNo(), payment.getOrderNo(), payment.getUserId(),
                payment.getAmountMinor(), payment.getCurrencyCode(), payment.getStatus().name(),
                payment.getMerchantId(), effective == null ? null : effective.channelCode());
    }

    public RefundAttemptResponse refund(RefundAttemptRequest request) {
        Payment payment = paymentRepository.findByPaymentNo(request.paymentNo())
                .orElseThrow(() -> BizException.of(ErrorCodes.NOT_FOUND, "payment not found: " + request.paymentNo()));
        if (payment.getStatus() != PaymentStatus.SUCCEEDED) {
            throw BizException.of(ErrorCodes.STATE_TRANSITION_VIOLATION,
                    "payment not refundable in status " + payment.getStatus());
        }
        // INV-6 / FR-024：渠道取自被退支付单的生效支付渠道，经门面精确解析——不调 Router、不硬编码
        ChannelTarget effective = resolveEffectiveTarget(request.paymentNo());
        String channelCode = effective.channelCode();
        // spec 030 / FR-153（T64）：退款是<b>反向路径</b>——没有入站 HTTP 请求，染色 ThreadLocal 为空。
        // 必须用<b>落库的模态</b>（生效渠道单行的 channelMode）包裹渠道调用；
        // 不包裹的话，沙箱支付单的退款会退化成走 mock 渠道——原渠道的钱根本没退。
        // spec 037 / T4：解析与调用都收进门面（`refund` 按 command.channelCode() 精确解析）。
        // spec 037 / T5b（FR-013）：模态的**施加**也收进门面（网关域）——本类只把
        // 「这一笔当初记的是哪种模态」交给门面，不再自己读染色上下文。
        // spec 041 / T18：契约改为 common-dto 的 ChannelRefundCommand / ChannelRefundReceipt；
        // 模态随 ChannelTarget 一并回带（四者同源取自同一条渠道单行）。
        // ⚠️ 登记在案（spec 041 / T18 修正的既有缺陷，spec 030 / FR-106）：改造前这里走
        // RefundRequest 的 5 参兼容构造 ⇒ channelTransactionId 恒 null。而
        // ChannelRefundCommand 明确要求真实渠道 MUST 带渠道交易号（退款是对原支付的操作，
        // 渠道靠原交易号定位原单），stripe / wechat / alipay 三个真实插件都会因 null 直接拒绝退款。
        // 生效渠道单行的 channel_reference 正是「原交易的渠道交易号」，故此处补上。
        // mock 路径不使用该字段（自己铸造 refund-ref），故既有断言零影响。
        ChannelRefundReceipt receipt = channelGateway.refund(new ChannelRefundCommand(
                effective.channelNo(), request.paymentNo(), request.refundNo(),
                request.amountMinor(), request.currencyCode(), channelCode,
                effective.channelReference(), null, null, null), effective.mode());
        // D2（spec 018）：REFUND 渠道单记所属支付单金额（payment 金额），而非退款金额（request.amountMinor）。
        // FIX-4：退款渠道单的「创建 + 收敛 + 落库」整体归渠道域（写入口唯一，INV-005）——
        // payment 层只交出资金口径与权威渠道结果，不自己 new / converge / save，
        // 也不自己 catch 重复键（「重复键意味着什么」需要渠道引用的语义，只有渠道域能答）。
        channelGateway.recordRefundChannel(request.paymentNo(), channelCode,
                payment.getAmountMinor(), payment.getCurrencyCode(),
                receipt.status(), receipt.channelTransactionId(), receipt.reason());
        String mappedStatus = switch (receipt.status()) {
            case SUCCESS -> "SUCCEEDED";
            case FAILURE -> "FAILED";
            case UNKNOWN -> "UNKNOWN";
        };
        return new RefundAttemptResponse(request.refundNo(), mappedStatus, receipt.channelTransactionId());
    }

    /**
     * 解析被退支付单的<b>生效支付渠道</b>（FR-005 + spec 030 / FR-153）。
     *
     * <p>除渠道码外还带出<b>渠道单业务单号</b>（{@code ChannelRefundCommand} 的主键）、
     * <b>渠道交易号</b>（退款必须带）与<b>落库模态</b>（包裹渠道调用）——四者<b>同源</b>
     * 取自同一条渠道单行（由门面保证；见 {@link ChannelGateway#effectivePayTarget}）。</p>
     *
     * <p>查不到 → {@code INTERNAL_ERROR}，<b>绝不静默回落 MOCK</b>——这是数据异常，
     * 静默回落会让退款流向错误渠道（资金安全红线）。</p>
     */
    private ChannelTarget resolveEffectiveTarget(String paymentNo) {
        return channelGateway.effectivePayTarget(paymentNo)
                .orElseThrow(() -> BizException.of(ErrorCodes.INTERNAL_ERROR,
                        "no effective payment channel for payment " + paymentNo
                                + " (refund must not guess or fall back to a default channel)"));
    }
}
