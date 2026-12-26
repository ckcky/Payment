package com.payment.payment.application;

import com.payment.common.core.error.BizException;
import com.payment.common.core.error.ErrorCodes;
import com.payment.common.core.observability.BusinessMetrics;
import com.payment.common.core.observability.NoopBusinessMetrics;
import com.payment.common.core.observability.StructuredAuditLogger;
import com.payment.common.dto.rpc.PaymentSucceededRequest;
import com.payment.common.dto.channel.ChannelPayStatus;
import com.payment.channel.application.port.ChannelGateway;
import com.payment.payment.domain.Payment;
import com.payment.payment.domain.PaymentRepository;
import com.payment.payment.application.mq.PaymentEventPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

/**
 * 共享的「加载支付与当前尝试 → 应用渠道结果 → 持久化 → 支付指令编排」。
 * 回调（{@link PaymentCallbackService}）与未知收敛（{@link PaymentUnknownResolutionService}）复用，
 * 保证通知与记账只在支付真正迁移为成功时执行一次。
 *
 * <p>Feature 016（ADR-0054）职责归位：payment 退回<b>能力提供方</b>——支付成功后编排完成
 * 自身支付指令（渠道结果落 {@code channel_orders} + 记账 {@code ledgerGateway.postPaymentCapture}），
 * 业务侧扇出<b>仅通知 order-service</b>（order 为业务编排者，由其 transaction 层判定正常/surplus
 * 并驱动履约 / 自动退款）。payment MUST NOT 直调 FulfillmentGateway 或 AutoRefundGateway。</p>
 */
@Component
public class PaymentResultProcessor {

    private static final Logger log = LoggerFactory.getLogger(PaymentResultProcessor.class);

    private final PaymentRepository paymentRepository;
    /**
     * 渠道网关门面（spec 041 / T17）：回调路径经它<b>收敛渠道单并取回渠道码</b>，
     * 从而不持渠道单服务、不读渠道单聚合（ADR-0084 plan §2 / INV-003）。
     */
    private final ChannelGateway channelGateway;
    private final OrderGateway orderGateway;
    private final LedgerPostingGateway ledgerGateway;
    private final BusinessMetrics metrics;
    private final StructuredAuditLogger auditLogger;
    private final LimitSettlementHook limitSettlement;
    /** spec 029 / FR-201 / T29：`mq.enabled=true` 时存在，走事务消息；否则回落同步 Feign（FR-306）。 */
    private final PaymentEventPublisher mq;

    /**
     * 出站失败台账登记器（spec 034 §9.2 M7）：order notify 失败 → {@code ORDER_NOTIFY_SUCCEEDED}
     * PENDING 行（原请求重发 = 重放）。可选注入（required=false）：手工构造（既有测试）缺省
     * null = 不登记，行为与 034 前完全一致（SC-012）。
     */
    @Autowired(required = false)
    private com.payment.payment.application.posting.PostingPendingRecorder pendingRecorder;

    /**
     * 生产主构造：Spring 必须唯一确定地选它（另有测试用兼容构造，故显式标注）。
     *
     * <p><b>为什么 {@code channelGateway} 必须 {@code @Lazy}（spec 041 / T17）</b>：
     * 本类依赖门面后闭合了一个<b>装配环</b>——</p>
     * <pre>
     *   paymentResultProcessor
     *     → defaultChannelGateway → springChannelRegistry → 渠道插件（alipayChannelAdapter…）
     *     → PaymentResultPort（Payment 定义的入向端口）→ paymentCallbackService
     *     → paymentResultProcessor
     * </pre>
     * <p>环上的每一条边都是设计要求的：Payment→Channel 是正向调用边界（FR-007），
     * Channel→{@code PaymentResultPort} 是唯一允许的反向入向端口（FR-012 / INV-2）。
     * 因此环不能靠删边消除，只能在<b>装配期</b>把「用到才解析」的那一段延后——
     * {@code PaymentResultProcessor} 只在运行时（{@code applyAndNotify}）用门面，
     * 装配期用不到，故 {@code @Lazy} 不改变任何运行语义（与
     * {@code RefundResultProcessor} 对 {@code PaymentRefundGateway} 的处置同因同法）。</p>
     */
    @Autowired
    public PaymentResultProcessor(PaymentRepository paymentRepository,
                                  @Lazy ChannelGateway channelGateway,
                                  OrderGateway orderGateway,
                                  LedgerPostingGateway ledgerGateway,
                                  BusinessMetrics metrics,
                                  LimitSettlementHook limitSettlement,
                                  ObjectProvider<PaymentEventPublisher> mqProvider) {
        this(paymentRepository, channelGateway, orderGateway, ledgerGateway, metrics,
                new StructuredAuditLogger(), limitSettlement,
                mqProvider == null ? null : mqProvider.getIfAvailable());
    }

    /** 显式指定审计器（测试场景可捕获 FINANCIAL_AUDIT；生产走默认构造）。 */
    public PaymentResultProcessor(PaymentRepository paymentRepository,
                                  ChannelGateway channelGateway,
                                  OrderGateway orderGateway,
                                  LedgerPostingGateway ledgerGateway,
                                  BusinessMetrics metrics,
                                  StructuredAuditLogger auditLogger) {
        this(paymentRepository, channelGateway, orderGateway, ledgerGateway, metrics, auditLogger,
                LimitSettlementHook.noop(), null);
    }

    /** 全参构造：显式给出额度结算钩子（spec 027）。 */
    public PaymentResultProcessor(PaymentRepository paymentRepository,
                                  ChannelGateway channelGateway,
                                  OrderGateway orderGateway,
                                  LedgerPostingGateway ledgerGateway,
                                  BusinessMetrics metrics,
                                  StructuredAuditLogger auditLogger,
                                  LimitSettlementHook limitSettlement) {
        this(paymentRepository, channelGateway, orderGateway, ledgerGateway, metrics, auditLogger,
                limitSettlement, null);
    }

    /** 全参构造（含 MQ 发布器，spec 029）。 */
    public PaymentResultProcessor(PaymentRepository paymentRepository,
                                  ChannelGateway channelGateway,
                                  OrderGateway orderGateway,
                                  LedgerPostingGateway ledgerGateway,
                                  BusinessMetrics metrics,
                                  StructuredAuditLogger auditLogger,
                                  LimitSettlementHook limitSettlement,
                                  PaymentEventPublisher mq) {
        this.paymentRepository = paymentRepository;
        this.channelGateway = channelGateway;
        this.orderGateway = orderGateway;
        this.ledgerGateway = ledgerGateway;
        this.metrics = metrics;
        this.auditLogger = auditLogger;
        this.limitSettlement = limitSettlement;
        this.mq = mq;
    }

    /**
     * 兼容构造（Feature 028 / FR-036）：仅接「按 attempt 写」的渠道层端口兜底实现，
     * 保持既有「无账本 / 无指标」重载签名语义——既有测试零改动（SC-012）。
     *
     * <p>{@code InMemoryChannelOrderRepository} 已直接实现 {@link ChannelOrderService}，
     * 故既有测试传仓储即可匹配本构造，无需额外的仓储重载（避免重载歧义）。</p>
     */
    public PaymentResultProcessor(PaymentRepository paymentRepository,
                                  ChannelGateway channelGateway,
                                  OrderGateway orderGateway) {
        this(paymentRepository, channelGateway, orderGateway,
                facts -> {
                },
                new NoopBusinessMetrics());
    }

    /** 兼容构造：显式指定记账网关（测试场景），指标用空实现。 */
    public PaymentResultProcessor(PaymentRepository paymentRepository,
                                  ChannelGateway channelGateway,
                                  OrderGateway orderGateway,
                                  LedgerPostingGateway ledgerGateway) {
        this(paymentRepository, channelGateway, orderGateway, ledgerGateway, new NoopBusinessMetrics());
    }

    /** 兼容构造：显式指定记账网关与指标（测试场景），审计器取默认实现。 */
    public PaymentResultProcessor(PaymentRepository paymentRepository,
                                  ChannelGateway channelGateway,
                                  OrderGateway orderGateway,
                                  LedgerPostingGateway ledgerGateway,
                                  BusinessMetrics metrics) {
        this(paymentRepository, channelGateway, orderGateway, ledgerGateway, metrics,
                new StructuredAuditLogger(), LimitSettlementHook.noop());
    }

    /**
     * 返回支付是否真正发生了状态迁移（据此决定是否已触发订单通知与记账）。
     *
     * <p><b>spec 041 / T17</b>：入参一律是 common-dto 的三档结论（{@link ChannelPayStatus}）+
     * 渠道交易号——扣款回执与回调通知两条路径共用同一口径，Payment 域不再出现渠道域内部件
     * {@code ChannelResult}。渠道单的收敛与「记账用的渠道码」都经门面
     * {@link ChannelGateway#convergeChannelOrder} 一次取回，本类既不持渠道单服务、也不读渠道单
     * （ADR-0084 plan §2 / INV-003）。</p>
     *
     * @param paymentNo        支付单号（业务单号，ADR-0063）
     * @param status           渠道三档结论
     * @param channelReference 渠道交易号（可为 {@code null}：UNKNOWN 时渠道未读到）
     * @param reason           失败/无结论原因
     */
    public boolean applyAndNotify(String paymentNo, ChannelPayStatus status,
                                  String channelReference, String reason) {
        Payment payment = paymentRepository.findByPaymentNo(paymentNo)
                .orElseThrow(() -> BizException.of(ErrorCodes.NOT_FOUND, "payment not found: " + paymentNo));
        // spec 041：渠道单在**渠道侧**一个事务内收敛（载入 → 收敛 → 落库）；payment 侧不再
        // require / converge / save 三步编排渠道单——那是渠道域的生命周期。
        // 顺序不变：渠道事实先成形，payment 终态再反映它（plan §B4 风险点）。
        // retries=0：回调路径没有「请求内重试轮次」这回事（重试只发生在同步 charge 路径）。
        // 寻址键是渠道单**业务单号**（spec 041 / T16+T20）——payments 已不再持有 channel_orders.id。
        // 回带的 channelCode 是渠道单上记录的权威值（不是回调报文自报的那个），与改造前
        // 读 ChannelOrder#getChannelCode 的口径逐字相同。
        String channelCode = channelGateway.convergeChannelOrder(
                payment.getCurrentChannelNo(), status, channelReference, reason, 0);
        boolean changed = PaymentResultApplier.applyPayment(payment, status, reason);
        paymentRepository.save(payment);
        // spec 034 §6.3 / T18（C-23）：CLOSED 上的渠道迟到成功——终态吸收不变（Payment 不复活，
        // R-3），但「渠道已收款」事实必须告知 order 追回：计数 + late=true 通知，
        // order 既有 ORDER_NOT_PAYABLE surplus 分支自动原路退回（不改 order 判断逻辑）。
        boolean lateSuccessOnClosed = !changed && status == ChannelPayStatus.SUCCESS
                && payment.getStatus() == com.payment.payment.domain.PaymentStatus.CLOSED;
        if (lateSuccessOnClosed) {
            metrics.counter("payment.late_success_on_closed", 1.0, "module", "payment", "cause", "CANCELLED");
            log.warn("订单取消后渠道迟到成功（事实追回，Payment 不复活）paymentNo={} orderNo={}",
                    payment.getPaymentNo(), payment.getOrderNo());
        }
        if ((changed || lateSuccessOnClosed) && status == ChannelPayStatus.SUCCESS) {
            PaymentSucceededRequest request = PaymentResultApplier.toSucceededRequest(payment, lateSuccessOnClosed);
            // spec 029 / T28-T30、FR-201：payment.succeeded 改事务消息（点对点 → order），
            // 替代同步 OrderGateway.notifyPaymentSucceeded。SC-1：同步通知点清零。
            // 本地事务已在上方 save 完成，此处 prepare→commit 即可（INV-3「先事务后可见」）。
            if (mq != null) {
                try {
                    mq.publishPaymentSucceeded(request);
                } catch (RuntimeException ex) {
                    // commit 失败不回滚支付成功事实（INV-1）；半消息由回查按 payments 表补投
                    log.warn("MQ 发布 payment.succeeded 失败（事实不回滚，回查补投）paymentNo={} reason={}",
                            payment.getPaymentNo(), ex.getMessage());
                    metrics.counter("payment.order_notify_failed", 1.0, "module", "payment");
                    recordNotifyFailure(payment.getPaymentNo(), request, ex);
                }
            } else {
                try {
                    orderGateway.notifyPaymentSucceeded(request);
                } catch (RuntimeException ex) {
                    // 订单回写失败不得回滚支付成功事实（订单侧幂等 + 后续对账收敛）；
                    // Feature 016：order 不再抛 409——surplus 判定与自动退款发起归 order transaction 层。
                    // T109：不再静默吞异常——WARN + 指标留痕，供监控告警与对账兜底。
                    log.warn("支付成功通知 order 失败（事实不回滚，对账兜底）paymentNo={} orderNo={} reason={}",
                            payment.getPaymentNo(), payment.getOrderNo(), ex.getMessage());
                    metrics.counter("payment.order_notify_failed", 1.0, "module", "payment");
                    recordNotifyFailure(payment.getPaymentNo(), request, ex);
                    // spec 002 / T024：「订单非法前态拒绝」是资金风险信号——钱已收、订单侧不认，
                    // 仅靠通用指标会被淹没在 RPC 抖动里，故单独审计留痕 + 专用指标，供人工介入与对账兜底。
                    if (isIllegalOrderState(ex)) {
                        auditLogger.audit("payment.order_illegal_state_rejected", payment.getPaymentNo(),
                                payment.getAmountMinor(), payment.getCurrencyCode(),
                                payment.getStatus().name(), "ORDER_REJECTED",
                                "payment", payment.getPaymentNo());
                        metrics.counter("payment.order_illegal_state_rejected", 1.0, "module", "payment");
                        log.warn("订单非法前态拒绝：支付已成功但订单侧拒绝接收 paymentNo={} orderNo={} code={}",
                                payment.getPaymentNo(), payment.getOrderNo(), ((BizException) ex).getCode());
                    }
                }
            }
            // 已确认的支付成功 → 账本复式记账（Feature 004 / FR-006）；记账属 payment 层支付指令编排，
            // 保留在 payment 内（ADR-0054）。记账失败不回滚支付成功事实，进入待记账由对账兜底（ADR-0009）。
            // Feature 015 / C2：幂等键用 paymentNo 维度（PAYMENT:{paymentNo}），
            // 一交易多支付单时每张支付单独立记账，不再复用支付幂等键避免撞键静默少记账。
            //
            // spec 031（FR-101 / ADR-0077）：改传**已确认财务事实**（Financial Fact）——
            // paymentNo + merchantId + 渠道码 + 金额；科目/借贷由账本按 Posting Rule 推导。
            // spec 034 / T18：late-success 路径不记账（capture 时点已过，plan §4——order 超付
            // 分支产生的 REFUND 冲正记账由 reconciliation 差异处置发现与处置）。
            if (changed) {
                ledgerGateway.postPaymentCapture(new LedgerPostingGateway.PaymentCaptureFacts(
                        payment.getPaymentNo(), payment.getMerchantId(), channelCode,
                        payment.getAmountMinor(), 0L, 0L, payment.getCurrencyCode()));
            }
        }
        // 额度结算（spec 027 / FR-013，ADR-0071 D4/D12）：与记账**同级**挂在 changed=true 分支，
        // 保证「支付真正发生状态迁移」才结算一次。UNKNOWN 不结算（INV-5：保守占用，不猜成败）。
        //
        // 结算失败不回滚支付事实（ADR-0009 哲学）：钩子内部走 REQUIRES_NEW 独立短事务并自行吞掉
        // 异常，残留不一致由 LimitCompensationScanner 以 payment 为事实源收敛（FR-016）。
        if (changed && status != ChannelPayStatus.UNKNOWN) {
            limitSettlement.settle(payment);
        }
        return changed;
    }

    /** 订单侧「非法前态拒绝」的语义码：订单不在可支付状态（如已支付 / 已关闭）。 */
    private static boolean isIllegalOrderState(Throwable ex) {
        if (!(ex instanceof BizException biz)) {
            return false;
        }
        String code = biz.getCode();
        return ErrorCodes.STATE_TRANSITION_VIOLATION.equals(code)
                || ErrorCodes.ORDER_NOT_PAYABLE.equals(code);
    }

    /**
     * order notify 失败 → 出站失败台账登记（spec 034 §9.2 M7）：原请求载荷落
     * {@code ORDER_NOTIFY_SUCCEEDED:{paymentNo}} PENDING 行，由补投器退避重发；
     * 登记自身失败不抛（R-1：支付成功事实永不因台账写入失败回滚）。
     */
    private void recordNotifyFailure(String paymentNo, PaymentSucceededRequest request, RuntimeException ex) {
        if (pendingRecorder == null) {
            return; // 手工构造（既有测试）缺省不登记
        }
        pendingRecorder.recordFailure(
                com.payment.payment.application.posting.PostingEventTypes.ORDER_NOTIFY_SUCCEEDED,
                "PAYMENT", paymentNo,
                com.payment.payment.application.posting.PostingEventTypes.ORDER_NOTIFY_SUCCEEDED + ":" + paymentNo,
                request, ex.getMessage());
    }
}
