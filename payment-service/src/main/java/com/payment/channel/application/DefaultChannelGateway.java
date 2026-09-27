package com.payment.channel.application;

import com.payment.channel.application.port.ChannelGateway;
import com.payment.channel.domain.ChannelOrder;
import com.payment.channel.domain.ChannelOrderStatus;
import com.payment.common.core.dye.DyeContext;
import com.payment.common.core.dye.DyeMode;
import com.payment.common.core.id.BusinessNoType;
import com.payment.common.core.id.BusinessNos;
import com.payment.common.core.observability.BusinessMetrics;
import com.payment.common.dto.channel.ChannelPayCommand;
import com.payment.common.dto.channel.ChannelPayReceipt;
import com.payment.common.dto.channel.ChannelPayStatus;
import com.payment.common.dto.channel.ChannelQueryCommand;
import com.payment.common.dto.channel.ChannelQuerySnapshot;
import com.payment.common.dto.channel.ChannelRefundCommand;
import com.payment.common.dto.channel.ChannelRefundReceipt;
import com.payment.common.dto.channel.ChannelRefundStatus;
import com.payment.common.dto.channel.ChannelRouteContext;
import com.payment.common.dto.channel.ChannelTarget;
import com.payment.common.dto.channel.PayCredential;
import com.payment.common.dto.channel.PaymentScene;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 渠道网关门面实现（spec 037 / FR-007 / FR-008；spec 041 / T16 承接扣款模板方法）。
 *
 * <h3>职责</h3>
 * <ol>
 *   <li><b>解析与委托</b>：把「按渠道码解析出渠道实现」这件事收进网关域
 *       （{@link #refund} / {@link #query} 是<b>薄委托 + 契约翻译</b>：翻译只在
 *       {@code toRefundRequest}/{@code toRefundReceipt} 与 {@code toQueryRequest}/{@code toQuerySnapshot}
 *       四处发生，spec 041 / T18）；</li>
 *   <li><b>扣款模板方法</b>（spec 041 / T16 / FR-004）：{@link #pay} 固定执行
 *       「命令校验 → 幂等创建/复用渠道单 → 定位插件 → 外部调用（含内联重试）→ 收敛 → 回执」。</li>
 * </ol>
 *
 * <h3>为什么「扣款编排」可以放在这里（而 Payment 侧不行）</h3>
 * <p>渠道单（{@code channel_orders}）是<b>渠道层的订单</b>：它的开立、收敛与落库都是渠道域
 * 内部事务。把这段编排收在门面<b>内侧</b>，Payment 依然只看到
 * {@link ChannelPayCommand} 与 {@link ChannelPayReceipt} 两个 common-dto 契约
 * ——看不到渠道单、看不到 {@link ChannelRegistry}、看不到 {@link ChannelResult}（INV-003）。
 * 反过来，让 Payment 侧代做（改造前的形态）就等于把渠道单的生命周期编排写进资金动作域。</p>
 *
 * <h3>重试为什么在门面内侧（而不是调用方按回执决定）</h3>
 * <p>可重试性只看<b>通信响应码</b>，而 {@link ChannelPayReceipt} 按 spec 037 的设计刻意只给
 * 三档结论、不携带任何响应码；其中 {@code UNKNOWN} <b>同时</b>覆盖「通信失败（该重试）」与
 * 「通信成功但业务无结论（不该重试）」两种相反语义。故重试环只能在能看见响应码的这一侧。
 * 收敛因此只发生<b>一次</b>（携带真实重试次数），符合 ADR-0013「重试不落库，最终一次性写入」。
 * 详见 {@link ChargeRetryPolicy} 的 javadoc。</p>
 *
 * <h3>为什么允许 {@code registry} / {@code router} 为 null</h3>
 * <p>既有测试用「单通道兼容构造」直接注入一个 {@link PaymentChannel}；改造前那些类持有的是
 * 可空的 {@code channelRegistry} / {@code channelRouter}（{@code null} 表示「无注册表 ⇒ 跳过
 * 场景校验」「无 Router ⇒ 恒等回落」）。本实现保留同样的可空语义，让既有测试断言
 * <b>零修改</b>（NFR-2 / FR-036）。</p>
 *
 * <p>同理，{@code channelOrderService} / {@code retryPolicy} 也可为空（兼容构造）：
 * 缺失时 {@link #pay} 退化为「现场铸造单号 + 单次调用 + 不落渠道单」——
 * 只有测试会走这条路径，生产装配恒注入两者。</p>
 */
@Component
public class DefaultChannelGateway implements ChannelGateway {

    private static final Logger LOGGER = LoggerFactory.getLogger(DefaultChannelGateway.class);

    private static final String MODULE = "payment";

    /** spec 041：演示收银台截住扣款时给出的受理说明（不进日志正文以外的任何持久化）。 */
    private static final String DEFERRED_TO_CASHIER = "deferred to demo cashier";

    /** 重试耗尽后的原因标记（原 {@code PaymentRetryService#EXHAUSTED_REASON}，spec 041 / T16 随重试下沉）。 */
    public static final String EXHAUSTED_REASON = "RETRY_EXHAUSTED";

    private final ChannelRegistry registry;
    private final ChannelRouter router;
    /**
     * 扣款派发策略（spec 041 / FR-021）：{@code null} 表示「无策略」——兼容构造下恒不截住，
     * 派发行为与改造前逐字一致。生产由 {@code DemoCashierDispatchPolicy} 装配。
     */
    private final ChargeDispatchPolicy dispatchPolicy;
    /**
     * 渠道单服务（spec 041 / T16）：扣款模板方法用它<b>幂等创建/复用</b>渠道单并<b>收敛</b>。
     * {@code null}（兼容构造）⇒ 不落渠道单，只现场铸造单号（见类 javadoc）。
     */
    private final ChannelOrderService channelOrderService;
    /** 内联重试策略；{@code null}（兼容构造）⇒ 只调一次（等价于 {@link ChargeRetryPolicy#none()}）。 */
    private final ChargeRetryPolicy retryPolicy;
    /** 业务指标；{@code null} ⇒ 不计数（兼容构造）。 */
    private final BusinessMetrics metrics;

    /**
     * 生产装配（Spring 唯一确定地选它）：注入注册表、路由器、派发策略、渠道单服务与重试策略。
     *
     * <p>{@code router} 允许为 {@code null}（部分兼容配置下无 Router）——缺失时按
     * 「无 Router」处理，与改造前逐字一致。</p>
     */
    @Autowired
    public DefaultChannelGateway(ChannelRegistry registry, ChannelRouter router,
                                 ObjectProvider<ChargeDispatchPolicy> dispatchPolicy,
                                 ObjectProvider<ChannelOrderService> channelOrderService,
                                 ObjectProvider<ChargeRetryPolicy> retryPolicy,
                                 ObjectProvider<BusinessMetrics> metrics) {
        this.registry = registry;
        this.router = router;
        this.dispatchPolicy = dispatchPolicy == null ? null : dispatchPolicy.getIfAvailable();
        this.channelOrderService = channelOrderService == null ? null : channelOrderService.getIfAvailable();
        this.retryPolicy = retryPolicy == null ? null : retryPolicy.getIfAvailable();
        this.metrics = metrics == null ? null : metrics.getIfAvailable();
    }

    /**
     * 显式装配（测试与显式配置用）：不经过 {@code ObjectProvider}；不接业务指标。
     */
    public DefaultChannelGateway(ChannelRegistry registry, ChannelRouter router,
                                 ChargeDispatchPolicy dispatchPolicy,
                                 ChannelOrderService channelOrderService,
                                 ChargeRetryPolicy retryPolicy) {
        this(registry, router, dispatchPolicy, channelOrderService, retryPolicy, null);
    }

    /**
     * 显式装配（测试与显式配置用）：额外注入业务指标。
     *
     * <p>{@code payment.retry} / {@code payment.retry_exhausted} 两个计数由本类在重试环内发出
     * （spec 041 / T16 随重试一起下沉）；不接指标时这两个信号会静默消失，故显式装配路径
     * 也必须能传它。</p>
     */
    public DefaultChannelGateway(ChannelRegistry registry, ChannelRouter router,
                                 ChargeDispatchPolicy dispatchPolicy,
                                 ChannelOrderService channelOrderService,
                                 ChargeRetryPolicy retryPolicy,
                                 BusinessMetrics metrics) {
        this.registry = registry;
        this.router = router;
        this.dispatchPolicy = dispatchPolicy;
        this.channelOrderService = channelOrderService;
        this.retryPolicy = retryPolicy;
        this.metrics = metrics;
    }

    /** 便捷构造：无渠道单服务、无重试策略（兼容路径的显式写法）。 */
    public DefaultChannelGateway(ChannelRegistry registry, ChannelRouter router,
                                 ChargeDispatchPolicy dispatchPolicy) {
        this(registry, router, dispatchPolicy, null, null);
    }

    /** 便捷构造：只有注册表、无 Router、无派发策略（兼容路径的显式写法）。 */
    public DefaultChannelGateway(ChannelRegistry registry, ChannelRouter router) {
        this(registry, router, (ChargeDispatchPolicy) null, null, null);
    }

    /** 便捷构造：只有注册表、无 Router（兼容路径的显式写法）。 */
    public DefaultChannelGateway(ChannelRegistry registry) {
        this(registry, null, (ChargeDispatchPolicy) null, null, null);
    }

    /**
     * 兼容构造：单通道（既有测试的注入形态）⇒ 包装为单通道注册表 + 恒等路由。
     *
     * <p>与改造前 {@code singleChannelRegistry(channel)} + {@code identityRouter(channel)}
     * 两个垫片的语义逐字等价。</p>
     */
    public DefaultChannelGateway(PaymentChannel singleChannel) {
        this(new SingleChannelRegistry(singleChannel), null);
    }

    @Override
    public String route(ChannelRouteContext context) {
        if (router != null) {
            return router.route(context);
        }
        // 兼容路径（无 Router）：显式码优先，缺省 MOCK —— 与改造前逐字一致
        String requested = context == null ? null : context.requestedChannelCode();
        return requested == null || requested.isBlank() ? "MOCK" : requested;
    }

    /**
     * 扣款模板方法（spec 041 / T16 / FR-004）。
     *
     * <h3>为什么裁决在解析渠道<b>之前</b></h3>
     * <p>策略返回凭证意味着「平台尚未向渠道发起扣款」。若先解析再让渠道实现自己返回凭证，
     * 则渠道实现<b>已被触达</b>，与「未发起」自相矛盾（{@code PaymentDeferredChannelTest}
     * 断言延迟路径下渠道 MUST NOT 被调用）。故顺序固定为：开单 → 裁决 →（不截住时）解析 → charge。</p>
     *
     * <h3>凭证路径不收敛渠道单</h3>
     * <p>{@code credential} 非空 = 渠道仅受理、买家尚未付款。此时渠道单保持「待付款」，
     * <b>不</b>收敛——把「已受理」当成「已收款」是资金事故（INV-6）。</p>
     */
    @Override
    public ChannelPayReceipt pay(ChannelPayCommand command) {
        if (command == null) {
            throw new IllegalArgumentException("channel pay command must not be null");
        }
        ChannelOrder order = openOrReuseChannelOrder(command);
        String channelNo = order == null ? BusinessNos.of(BusinessNoType.CHANNEL) : order.getChannelNo();

        PayCredential deferred = deferredCredential(command);
        if (deferred != null) {
            // 不触达渠道实现：直接给「已受理、买家未付款」的凭证，payment 停 PROCESSING。
            return new ChannelPayReceipt(ChannelPayStatus.UNKNOWN, channelNo, null,
                    DEFERRED_TO_CASHIER, deferred);
        }

        ChargeOutcome outcome = chargeWithInlineRetry(command);
        if (order != null) {
            // 收敛只发生一次：渠道事实先成形，Payment 侧再推进自己的聚合（FR-004 / ADR-0013）。
            channelOrderService.converge(channelNo, outcome.result(), outcome.retries());
        }
        return toReceipt(outcome.result(), channelNo);
    }

    /**
     * 幂等创建/复用渠道单（FR-004 第②步；Payment 1:1 ChannelOrder）。
     *
     * <p>幂等键是 {@code paymentNo}：同一支付单重复调用 MUST 复用同一条渠道单，
     * 绝不新建第二条（新开一条会让「这笔钱走的哪个渠道 / 哪条渠道引用」变成多值）。</p>
     *
     * @return 渠道单；兼容构造（无渠道单服务）时返回 {@code null}
     */
    private ChannelOrder openOrReuseChannelOrder(ChannelPayCommand command) {
        if (channelOrderService == null) {
            return null;
        }
        return channelOrderService.findChannelOrder(command.paymentNo())
                .orElseGet(() -> channelOrderService.openChannelOrder(
                        command.paymentNo(), command.channelCode(),
                        command.amountMinor(), command.currencyCode()));
    }

    /** 派发策略裁决；无策略（兼容构造）恒返回 {@code null}。 */
    private PayCredential deferredCredential(ChannelPayCommand command) {
        if (dispatchPolicy == null) {
            return null;
        }
        return dispatchPolicy.deferredCredential(toChargeRequest(command)).orElse(null);
    }

    /**
     * 外部调用 + 内联退避重放（ADR-0012~0014 修订版）。
     *
     * <p>重试在<b>本次请求线程内</b>同步退避，<b>不落库</b>；同一渠道单重放（幂等键不变），
     * 绝不创建第二条渠道单。重试耗尽且结果仍不确定 ⇒ 结果保持 UNKNOWN、reason 记为
     * {@value #EXHAUSTED_REASON}，由主动查询收敛，<b>绝不臆断成败</b>。</p>
     */
    private ChargeOutcome chargeWithInlineRetry(ChannelPayCommand command) {
        ChargeRetryPolicy policy = retryPolicy == null ? ChargeRetryPolicy.none() : retryPolicy;
        ChannelResult result = chargeOnce(command);
        int retries = 0;
        while (result.retryable() && (retries + 1) < policy.maxAttempts()) {
            Duration backoff = policy.backoffFor(retries);
            LOGGER.warn("渠道通信失败（{}），第 {} 次重试，退避 {}ms: {}",
                    result.transportCode(), retries + 1, backoff.toMillis(), result.reason());
            sleep(backoff);
            count("payment.retry");
            result = chargeOnce(command); // 同一渠道单重放，幂等键不变（ADR-0014）
            retries++;
        }
        if (result.retryable()) {
            count("payment.retry_exhausted");
            LOGGER.warn("渠道通信失败重试耗尽（{} 次调用，上限 {}），支付进 UNKNOWN 待主动查询收敛: {}",
                    retries + 1, policy.maxAttempts(), result.transportCode());
            result = result.withReason(EXHAUSTED_REASON);
        }
        return new ChargeOutcome(result, retries);
    }

    /** 单次渠道调用（不重试、不落库）。 */
    private ChannelResult chargeOnce(ChannelPayCommand command) {
        return requireRegistry().resolve(command.channelCode()).charge(toChargeRequest(command));
    }

    /**
     * common-dto 扣款指令 → 渠道域内部请求（spec 041 / T16 的翻译层）。
     *
     * <p>翻译只发生在这一个方法里：契约（common-dto）与内部件（{@code ChargeRequest}）
     * 各自的演进因此互不牵制，插件看到的始终是渠道域自己的类型。</p>
     */
    private static ChargeRequest toChargeRequest(ChannelPayCommand command) {
        return new ChargeRequest(command.paymentNo(), command.amountMinor(),
                command.currencyCode(), command.channelCode(),
                command.scene(), command.goods(), command.expireAt(), command.payer(),
                command.attach(), command.channelExtra(), command.orderNo());
    }

    /** 渠道域内部结果 → 跨域回执（含网关业务单号，spec 041 / T16）。 */
    private static ChannelPayReceipt toReceipt(ChannelResult result, String channelNo) {
        ChannelPayStatus status = switch (result.status()) {
            case SUCCESS -> ChannelPayStatus.SUCCESS;
            case FAILURE -> ChannelPayStatus.FAILURE;
            case UNKNOWN -> ChannelPayStatus.UNKNOWN;
        };
        return new ChannelPayReceipt(status, channelNo, result.channelReference(),
                result.reason(), result.credential());
    }

    private void count(String name) {
        if (metrics != null) {
            metrics.counter(name, 1.0, "module", MODULE);
        }
    }

    private static void sleep(Duration backoff) {
        if (backoff == null || backoff.isZero() || backoff.isNegative()) {
            return;
        }
        try {
            Thread.sleep(backoff.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("retry interrupted", e);
        }
    }

    /**
     * 退款（spec 041 / T18）：跨域契约 → 渠道域内部件 → 调用 → 跨域回执。
     *
     * <p>翻译只发生在 {@link #toRefundRequest} / {@link #toRefundReceipt} 两处，
     * 与扣款的 {@code toChargeRequest} / {@code toReceipt} 同构——契约与内部件各自演进互不牵制，
     * 插件看到的始终是渠道域自己的类型（INV-009）。</p>
     */
    @Override
    public ChannelRefundReceipt refund(ChannelRefundCommand command, DyeMode mode) {
        if (command == null) {
            throw new IllegalArgumentException("channel refund command must not be null");
        }
        ChannelResult result = inMode(mode, () -> requireRegistry()
                .resolve(command.channelCode()).refund(toRefundRequest(command)));
        return toRefundReceipt(result);
    }

    /**
     * 主动查询（spec 041 / T18）：跨域契约 → 渠道域内部件 → 调用 → 跨域快照。
     *
     * <p>快照以 {@code command.channelNo()} 回指被查询的渠道单（FR-005）。金额/币种恒为
     * {@code null}——{@link ChannelResult} 不携带金额，网关<b>MUST NOT</b> 编造一个
     * 「0 元」出来（那会制造一批假差异；口径见 {@link ChannelQuerySnapshot#hasAmount()}）。</p>
     */
    @Override
    public ChannelQuerySnapshot query(ChannelQueryCommand command, DyeMode mode) {
        if (command == null) {
            throw new IllegalArgumentException("channel query command must not be null");
        }
        ChannelResult result = inMode(mode, () -> requireRegistry()
                .resolve(command.channelCode()).queryStatus(toQueryRequest(command)));
        return toQuerySnapshot(command.channelNo(), result);
    }

    /** common-dto 退款指令 → 渠道域内部请求（spec 041 / T18 的翻译层）。 */
    private static RefundRequest toRefundRequest(ChannelRefundCommand command) {
        return new RefundRequest(command.paymentNo(), command.refundNo(),
                command.amountMinor(), command.currencyCode(), command.channelCode(),
                command.channelTransactionId(), command.outRequestNo(), command.reason(),
                command.refundNotifyUrl());
    }

    /** common-dto 查询指令 → 渠道域内部请求（spec 041 / T18 的翻译层）。 */
    private static QueryStatusRequest toQueryRequest(ChannelQueryCommand command) {
        return new QueryStatusRequest(command.paymentNo(), command.transactionId(),
                command.idempotencyKey(), command.channelTransactionId());
    }

    /** 渠道域内部结果 → 跨域退款回执（spec 041 / T18）。 */
    private static ChannelRefundReceipt toRefundReceipt(ChannelResult result) {
        return new ChannelRefundReceipt(toRefundStatus(result.status()),
                result.channelReference(), result.reason());
    }

    /** 渠道域内部结果 → 跨域查询快照（spec 041 / T18；金额/币种未读到即 {@code null}）。 */
    private static ChannelQuerySnapshot toQuerySnapshot(String channelNo, ChannelResult result) {
        return new ChannelQuerySnapshot(toPayStatus(result.status()), channelNo,
                result.channelReference(), null, null, result.reason());
    }

    private static ChannelRefundStatus toRefundStatus(ChannelResult.Status status) {
        return switch (status) {
            case SUCCESS -> ChannelRefundStatus.SUCCESS;
            case FAILURE -> ChannelRefundStatus.FAILURE;
            case UNKNOWN -> ChannelRefundStatus.UNKNOWN;
        };
    }

    private static ChannelPayStatus toPayStatus(ChannelResult.Status status) {
        return switch (status) {
            case SUCCESS -> ChannelPayStatus.SUCCESS;
            case FAILURE -> ChannelPayStatus.FAILURE;
            case UNKNOWN -> ChannelPayStatus.UNKNOWN;
        };
    }

    /**
     * 在指定模态下执行渠道调用（FR-013：模态判定的施加点收在网关域）。
     *
     * <p>{@code mode == null} ⇒ 不施加（沿用当前染色）。{@code DyeContext.callWith} 用
     * try/finally 恢复原值且<b>不吞异常</b>，故与改造前 Payment 侧自己包裹的语义逐字一致
     * （NFR-2）。</p>
     */
    private static <T> T inMode(DyeMode mode, Supplier<T> call) {
        return mode == null ? call.get() : DyeContext.callWith(mode, call);
    }

    @Override
    public Set<PaymentScene> supportedScenes(String channelCode) {
        if (registry == null) {
            return null; // 兼容路径：无注册表 ⇒ 调用方跳过场景校验（NFR-2）
        }
        return registry.resolve(channelCode).supportedScenes();
    }

    @Override
    public Set<String> registeredChannelCodes() {
        return requireRegistry().registeredCodes();
    }

    @Override
    public Optional<String> recordedChannelCode(String paymentNo) {
        if (channelOrderService == null || paymentNo == null || paymentNo.isBlank()) {
            return Optional.empty();
        }
        return channelOrderService.findChannelOrder(paymentNo)
                .map(ChannelOrder::getChannelCode)
                .filter(code -> code != null && !code.isBlank());
    }

    /**
     * 收敛渠道单（spec 041 / T17）：载入 → 记重试轮次 → 收敛 → 落库，全在渠道域内完成，
     * 并把渠道码回带（账本记账的权威渠道身份）。
     *
     * <p>兼容构造（无渠道单服务）下无渠道单可收敛 ⇒ 抛
     * {@link IllegalStateException}，与 {@link #requireRegistry} 对「缺注册表」的处置同口径：
     * 这是装配缺失（编程错误），不是可静默回落的业务分支。生产装配恒注入渠道单服务。</p>
     */
    @Override
    public String convergeChannelOrder(String channelNo, ChannelPayStatus status,
                                       String channelReference, String reason, int retries) {
        return requireChannelOrderService()
                .converge(channelNo, status, channelReference, reason, retries)
                .getChannelCode();
    }

    @Override
    public void requireRegistered(String channelCode) {
        // 委托解析即校验：未注册由注册表抛 INVALID_ARGUMENT（错误口径与 query 一致）
        requireRegistry().resolve(channelCode);
    }

    // ---------- 反向路径事实回带与渠道单写入（spec 041 / T18 / INV-003） ----------

    @Override
    public Optional<ChannelTarget> recordedPayTarget(String paymentNo) {
        return firstTarget(paymentNo, ChannelOrder.TYPE_PAYMENT, false, false);
    }

    @Override
    public Optional<ChannelTarget> effectivePayTarget(String paymentNo) {
        return firstTarget(paymentNo, ChannelOrder.TYPE_PAYMENT, true, false);
    }

    @Override
    public Optional<ChannelTarget> recordedRefundTarget(String paymentNo) {
        return firstTarget(paymentNo, ChannelOrder.TYPE_REFUND, false, false);
    }

    @Override
    public Optional<ChannelTarget> succeededRefundTarget(String paymentNo) {
        return firstTarget(paymentNo, ChannelOrder.TYPE_REFUND, true, true);
    }

    @Override
    public Optional<ChannelTarget> channelOrderTarget(String channelNo) {
        if (channelOrderService == null || channelNo == null || channelNo.isBlank()) {
            return Optional.empty();
        }
        return channelOrderService.findByChannelNo(channelNo).map(DefaultChannelGateway::toTarget);
    }

    @Override
    public List<String> recordedPayChannelReferences(String paymentNo) {
        if (channelOrderService == null || paymentNo == null || paymentNo.isBlank()) {
            return List.of();
        }
        return channelOrderService.findByPaymentNo(paymentNo).stream()
                .filter(a -> ChannelOrder.TYPE_PAYMENT.equals(a.getAttemptType()))
                .map(ChannelOrder::getChannelReference)
                .filter(ref -> ref != null && !ref.isBlank())
                .toList();
    }

    @Override
    public void recordRefundChannel(String paymentNo, String channelCode, long amountMinor,
                                    String currencyCode, ChannelRefundStatus status,
                                    String channelReference, String reason) {
        // 「创建 + 收敛 + 落库」整体归渠道单服务（写入口唯一，INV-005）：重复键语义由渠道域裁决。
        requireChannelOrderService().recordRefundAttempt(paymentNo, channelCode,
                amountMinor, currencyCode, status, channelReference, reason);
    }

    @Override
    public void convergeRefundChannel(String paymentNo, String channelReference,
                                      ChannelRefundStatus status, String reason) {
        RefundChannelConvergence.converge(
                requireChannelOrderService(), paymentNo, channelReference, status, reason);
    }

    /**
     * 按「尝试类型 + 是否要求终态成功」筛出渠道单事实（spec 041 / T18）。
     *
     * <p>选择规则的两条纪律都在这一个方法里，避免每个调用点各写一遍：</p>
     * <ul>
     *   <li><b>渠道码非空</b>：渠道码为空的行走不了任何反向路径（解析不出渠道实现）；</li>
     *   <li><b>确定性排序</b>：按主键 id <b>升序</b>取第一条（最先建的那次交互），
     *       除非要求「成功且带引用」（{@code latestSucceededWithReference}）——那种场景要的是
     *       <b>最终成功</b>那条流水，故按 id <b>降序</b>（spec 032 / C-22 修 H19）。</li>
     * </ul>
     *
     * <p>{@code id} 为 {@code null}（未落库的内存态）时排到末位，与改造前
     * {@code Comparator.nullsLast(...)} 的口径一致。</p>
     *
     * @param paymentNo                    所属支付单号
     * @param attemptType                  {@link ChannelOrder#TYPE_PAYMENT} / {@link ChannelOrder#TYPE_REFUND}
     * @param requireSucceeded             {@code true} = 只要 {@code SUCCEEDED} 行
     * @param latestSucceededWithReference {@code true} = 取 id 最大且带渠道引用的成功行（对账事实抽取）
     */
    private Optional<ChannelTarget> firstTarget(String paymentNo, String attemptType,
                                                boolean requireSucceeded,
                                                boolean latestSucceededWithReference) {
        if (channelOrderService == null || paymentNo == null || paymentNo.isBlank()) {
            return Optional.empty();
        }
        Comparator<ChannelOrder> byId = Comparator.comparing(ChannelOrder::getId,
                Comparator.nullsLast(Comparator.naturalOrder()));
        return channelOrderService.findByPaymentNo(paymentNo).stream()
                .filter(a -> attemptType.equals(a.getAttemptType()))
                .filter(a -> a.getChannelCode() != null && !a.getChannelCode().isBlank())
                .filter(a -> requireSucceeded
                        ? a.getStatus() == ChannelOrderStatus.SUCCEEDED
                        : a.getStatus() != ChannelOrderStatus.PENDING)
                .filter(a -> !latestSucceededWithReference
                        || (a.getChannelReference() != null && !a.getChannelReference().isBlank()))
                .sorted(latestSucceededWithReference ? byId.reversed() : byId)
                .findFirst()
                .map(DefaultChannelGateway::toTarget);
    }

    /** 渠道单聚合 → 跨域事实（spec 041 / T18）。只带业务单号，不带 {@code channel_orders.id}（ADR-0063）。 */
    private static ChannelTarget toTarget(ChannelOrder order) {
        return new ChannelTarget(order.getChannelNo(), order.getPaymentNo(), order.getChannelCode(),
                order.getChannelReference(), order.getRequestedAt(), order.getChannelMode());
    }

    /** 渠道单服务缺失（兼容构造）时的统一处置：装配缺失属编程错误，不静默回落。 */
    private ChannelOrderService requireChannelOrderService() {
        if (channelOrderService == null) {
            throw new IllegalStateException(
                    "channel gateway has no channel order service: channel order operations require one");
        }
        return channelOrderService;
    }

    private ChannelRegistry requireRegistry() {
        if (registry == null) {
            throw new IllegalStateException(
                    "channel gateway has no registry: channel resolution requires a ChannelRegistry");
        }
        return registry;
    }

    /** 一次扣款的最终结果与实际重试次数（重试次数随收敛一次性落库，ADR-0013）。 */
    private record ChargeOutcome(ChannelResult result, int retries) {
    }
}
