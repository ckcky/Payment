package com.payment.payment.application;

import com.payment.common.core.error.BizException;
import com.payment.common.core.error.ErrorCodes;
import com.payment.common.core.observability.BusinessMetrics;
import com.payment.common.core.observability.StructuredAuditLogger;
import com.payment.channel.application.port.ChannelGateway;
import com.payment.common.dto.channel.ChannelPayCommand;
import com.payment.common.dto.channel.ChannelPayReceipt;
import com.payment.common.dto.channel.ChannelPayStatus;
import com.payment.common.dto.rpc.CreatePaymentRequest;
import com.payment.common.dto.channel.ChannelRouteContext;
import com.payment.payment.domain.Payment;
import com.payment.payment.domain.PaymentRepository;
import com.payment.payment.domain.PaymentStatus;
import com.payment.payment.application.mq.PaymentEventPublisher;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 支付意图创建（T037）：幂等受理、创建支付、经渠道网关扣款并应用结果。
 *
 * <p>幂等键以 {@code payment:create} 作用域登记：先于扣款登记（避免并发重复重复扣款），
 * 重复请求返回首次结果。</p>
 *
 * <p><b>选路（Feature 028 / FR-023，ADR-0073）</b>：选路 MUST 发生在<b>建单之前</b>——
 * 以最终 {@code channelCode} 参与幂等键构造与支付单落库，<b>不得先落库再改写</b>
 * （否则出现「建单用 A、请求发往 B」的不一致窗口）。</p>
 *
 * <h3>spec 041 / T16：本类不再接触渠道单（INV-003）</h3>
 * <p>改造前本类经 {@code ChannelOrderService} 亲自开渠道单、亲自收敛渠道单，
 * 并在幂等重放路径上读渠道单取渠道码——那是<b>Payment 读写 ChannelOrder</b>，
 * 违反 INV-003。spec 041 把整段收进 {@link ChannelGateway#pay} 的模板方法：
 * 本类只说两个 common-dto 契约（{@link ChannelPayCommand} 进、{@link ChannelPayReceipt} 出），
 * 连 {@code ChannelResult} 都不再出现在本类的签名里。</p>
 */
@Service
public class PaymentApplicationService {

    private static final String MODULE = "payment";
    private static final org.slf4j.Logger LOGGER =
            org.slf4j.LoggerFactory.getLogger(PaymentApplicationService.class);

    private final PaymentRepository paymentRepository;
    private final PaymentPersistence paymentPersistence;
    private final OrderGateway orderGateway;
    private final LedgerPostingGateway ledgerGateway;
    private final BusinessMetrics metrics;
    private final StructuredAuditLogger auditLogger;
    /**
     * 渠道网关门面（spec 037 / FR-007 / INV-1；spec 041 / T16）：本类<b>只</b>经它接触渠道网关——
     * {@code ChannelRegistry} / {@code ChannelRouter} / {@code ChannelOrderService} 都是网关域
     * 内部件，不得出现在资金动作域。
     */
    private final ChannelGateway channelGateway;
    /** spec 029 / FR-201 / T28：`mq.enabled=true` 时存在，走事务消息；否则回落同步 Feign（FR-306）。 */
    private final PaymentEventPublisher mq;

    /** 生产主构造：Spring 必须唯一确定地选它（另有测试用兼容构造，故显式标注）。 */
    @Autowired
    public PaymentApplicationService(PaymentRepository paymentRepository,
                                     PaymentPersistence paymentPersistence,
                                     OrderGateway orderGateway,
                                     LedgerPostingGateway ledgerGateway,
                                     BusinessMetrics metrics,
                                     StructuredAuditLogger auditLogger,
                                     ChannelGateway channelGateway,
                                     ObjectProvider<PaymentEventPublisher> mqProvider) {
        this.paymentRepository = paymentRepository;
        this.paymentPersistence = paymentPersistence;
        this.orderGateway = orderGateway;
        this.ledgerGateway = ledgerGateway;
        this.metrics = metrics;
        this.auditLogger = auditLogger;
        this.channelGateway = channelGateway;
        this.mq = mqProvider == null ? null : mqProvider.getIfAvailable();
    }

    /**
     * 兼容构造（不接账本）：空记账网关（测试/账本未接入场景）；无注册表、无 Router 的门面。
     */
    public PaymentApplicationService(PaymentRepository paymentRepository,
                                     PaymentPersistence paymentPersistence,
                                     OrderGateway orderGateway,
                                     BusinessMetrics metrics,
                                     StructuredAuditLogger auditLogger,
                                     ChannelGateway channelGateway) {
        this(paymentRepository, paymentPersistence, orderGateway,
                facts -> {
                }, metrics, auditLogger, channelGateway, null);
    }

    /**
     * 账本兼容构造（Feature 028 / FR-036）：保留既有重载签名，内部包装为
     * 「空记账网关」——不接账本时记账调用被丢弃，行为与改造前逐字一致（SC-012）。
     *
     * <p><b>spec 041 / T18</b>：原「单通道」重载（参数为
     * {@code com.payment.channel.application.PaymentChannel}）已删除——那个类型是
     * <b>渠道域的内部件</b>，Payment 侧出现它即违反 ADR-0084 plan §2。调用方改为自己
     * 装配门面（{@code ChannelGateway.ofSingleChannel(channel)}）后传入，本类只见
     * {@link ChannelGateway} 一个渠道类型。</p>
     */
    public PaymentApplicationService(PaymentRepository paymentRepository,
                                     PaymentPersistence paymentPersistence,
                                     OrderGateway orderGateway,
                                     LedgerPostingGateway ledgerGateway,
                                     BusinessMetrics metrics,
                                     StructuredAuditLogger auditLogger,
                                     ChannelGateway channelGateway) {
        this(paymentRepository, paymentPersistence, orderGateway, ledgerGateway,
                metrics, auditLogger, channelGateway, null);
    }

    /**
     * 支付（spec 041）：应用服务主入口，流程固定为四步。
     *
     * <ol>
     *   <li><b>参数校验</b>：字段级由 Controller 的 {@code @Valid} 完成，此处做命令构造与
     *       领域不变量（金额 &gt; 0 由 {@link Payment} 聚合构造器保证）；</li>
     *   <li><b>建单</b>：选路 → 落库（幂等键兜底，重复请求返回首次结果）；</li>
     *   <li><b>调用渠道</b>：{@link ChannelGateway#pay} 的模板方法（开渠道单 → 外部调用 →
     *       收敛，全在渠道域内，事务之外）；</li>
     *   <li><b>应用结果</b>：关联渠道单号 → 落库 → 记账 → 通知 order → 返回结果。</li>
     * </ol>
     *
     * <p>幂等以数据库唯一约束 {@code uk_payments_idempotency_key} 兜底（非进程内内存登记）：
     * 先按幂等键回查，未命中则插入；并发/重启后的重复插入撞唯一约束，捕获后回查返回首次结果。
     * 持久化各自为独立短事务（见 {@link PaymentPersistence}），而外部渠道调用与跨服务履约 RPC
     * 均运行在事务之外，避免 DB 连接被网络调用长期占用（雪崩风险）。履约 RPC 失败不回滚支付成功事实。</p>
     */
    public PayResult pay(CreatePaymentRequest request) {
        return pay(CreatePaymentCommand.from(request));
    }

    /**
     * 支付（命令形态，流水线本体）。
     *
     * <p>本方法只做<b>编排</b>：每一步的实现细节都在对应私有方法里，
     * 任何一步的分支都不得回写到本方法（spec 041：编排方法 MUST 可逐行读出各步）。</p>
     */
    public PayResult pay(CreatePaymentCommand cmd) {
        // 1 参数校验与命令构造
        CreatePaymentCommand command = requireCommand(cmd);

        // 2 建单：选路 → 落库（payment 侧事务）→ 幂等判定
        String routedChannelCode = resolveChannelCode(command);
        PaymentPersistence.PendingPayment pending = paymentPersistence.insertPending(command, routedChannelCode);
        if (!pending.created()) {
            metrics.counter("payment.duplicate", 1.0, "module", MODULE);
            return new PayResult(pending.payment(),
                    channelCodeOf(pending.payment(), routedChannelCode), null);
        }
        metrics.counter("payment.initiated", 1.0, "module", MODULE);

        // 3 调用渠道：扣款模板方法（开单 / 重试 / 收敛都在渠道域内；事务之外）
        ChannelPayReceipt receipt =
                channelGateway.pay(toPayCommand(command, routedChannelCode, pending.payment()));

        // 4 应用结果：关联渠道单号 → 推进支付单 → 记账与下游编排
        return applyChannelResult(pending.payment(), routedChannelCode, receipt);
    }

    /**
     * 支付意图创建（兼容入口，spec 041 前既有形态）。
     *
     * <p>保留只为既有测试与旧脚本零改动；新代码一律用 {@link #pay(CreatePaymentCommand)}，
     * 它额外回带权威渠道码与付款链接。</p>
     */
    public Payment createPaymentIntent(CreatePaymentCommand cmd) {
        return pay(cmd).payment();
    }

    /** 步骤 1：命令非空校验（字段级校验由 {@code @Valid} 完成，此处只守入口不变量）。 */
    private CreatePaymentCommand requireCommand(CreatePaymentCommand cmd) {
        if (cmd == null) {
            throw BizException.of(ErrorCodes.INVALID_ARGUMENT, "create payment command must not be null");
        }
        return cmd;
    }

    /**
     * 步骤 3：把平台意图翻译成跨域扣款指令（FR-002 / spec 041 / T16）。
     *
     * <p>本方法只做<b>翻译</b>，不做任何「要不要调用」「怎么重试」「怎么收敛」的判断——
     * 那些都是渠道域的事（{@link ChannelGateway#pay} 模板方法 + 派发策略）。</p>
     *
     * <p>入向契约<b>不</b>携带 {@code channelNo}：渠道单号由渠道域铸造并随回执回带
     * （见 {@link ChannelPayCommand} 的 javadoc）。</p>
     */
    private ChannelPayCommand toPayCommand(CreatePaymentCommand cmd, String channelCode, Payment payment) {
        // spec 041：场景能力校验与回调地址拼装都不再是 payment 层的事——
        //   场景是否被支持由渠道网关在派发前裁决（INV-8「不静默降级」在网关侧守）；
        //   回调地址由各渠道 plugin 读自己的配置拼装（通知地址/跳回地址怎么写是渠道协议细节）。
        return new ChannelPayCommand(payment.getPaymentNo(), cmd.amountMinor(),
                cmd.currencyCode(), channelCode,
                null, null, null, null, null, null, null, cmd.orderNo());
    }

    /** 步骤 4：应用渠道回执（凭证 / 终态两条分支）。 */
    private PayResult applyChannelResult(Payment payment, String channelCode, ChannelPayReceipt receipt) {
        // 4a：把渠道单业务单号关联回支付单（PENDING → PROCESSING）。
        // spec 041 / T16+T20：关联的是渠道单的**业务单号**（CH+雪花），不是数值主键（ADR-0063）。
        paymentPersistence.attachChannelOrder(payment.getId(), receipt.channelNo());

        // spec 030 / FR-115（T30）· INV-6：凭证非空 ⇒ 渠道**仅受理**、买家尚未付款 ⇒
        // **不推进支付单**（停在 PROCESSING），不记账、不通知 order。
        // 钱还没到却走成功收敛路径＝把「已受理」当成「已收款」，是资金事故。
        // （渠道单侧同样不收敛——那是网关模板方法内部的判断。）
        if (receipt.hasCredential()) {
            // 只记凭证种类，绝不打印 payload（INV-2：凭证 MUST NOT 进明文日志）
            LOGGER.info("channel accepted with credential, payment stays PROCESSING paymentNo={} kind={}",
                    payment.getPaymentNo(), receipt.credential().kind());
            metrics.counter("payment.awaiting_buyer", 1.0, "module", MODULE);
            return new PayResult(payment, channelCode, receipt.credential().payload());
        }

        // 4b：渠道回执应用到支付单并落库（payment 侧独立短事务）
        PaymentPersistence.AppliedPayment applied =
                paymentPersistence.applyAndPersist(payment.getId(), receipt.status(), receipt.reason());
        if (applied.changed()) {
            recordTransition(applied.payment(), applied.fromStatus(), receipt.status());
        }
        if (applied.changed() && receipt.status() == ChannelPayStatus.SUCCESS) {
            notifyOrderSucceeded(applied.payment());
            postLedgerCapture(applied.payment(), channelCode);
        }
        return new PayResult(applied.payment(), channelCode, null);
    }

    /**
     * 步骤 4b：支付成功 → 通知 order（Feature 016 / ADR-0054）。
     *
     * <p>同步 charge 路径不再直调履约——通知统一由 orderGateway 异步于本请求之外完成
     * （见 {@code PaymentResultProcessor}）；此处仅编排自身支付指令。</p>
     */
    private void notifyOrderSucceeded(Payment payment) {
        // spec 029 / T28、FR-201：payment.succeeded 改事务消息（点对点 → order），
        // 替代同步 OrderGateway.notifyPaymentSucceeded。SC-1：同步通知点清零。
        if (mq != null) {
            try {
                mq.publishPaymentSucceeded(PaymentResultApplier.toSucceededRequest(payment));
            } catch (RuntimeException ex) {
                // commit 失败不回滚支付成功事实（INV-1）；半消息由回查按 payments 表补投
                metrics.counter("payment.order_notify_failed", 1.0, "module", MODULE);
            }
            return;
        }
        try {
            orderGateway.notifyPaymentSucceeded(PaymentResultApplier.toSucceededRequest(payment));
        } catch (RuntimeException ignored) {
            // 订单回写失败不得回滚支付成功事实（订单侧幂等 + 后续对账收敛）。
        }
    }

    /** 步骤 4b：已确认的支付成功 → 账本复式记账（Feature 004 / FR-006）。 */
    private void postLedgerCapture(Payment payment, String channelCode) {
        // 记账失败不回滚支付成功事实，进入待记账由对账兜底（ADR-0009，手续费 MVP 计 0）。
        //
        // spec 031（FR-101 / ADR-0077）：改传**已确认财务事实**（Financial Fact）；
        // 幂等键由账本按 {eventType}:{sourceId} 派生（原则 10），两条路径同 paymentNo 同键。
        ledgerGateway.postPaymentCapture(new LedgerPostingGateway.PaymentCaptureFacts(
                payment.getPaymentNo(), payment.getMerchantId(),
                channelCode, payment.getAmountMinor(), 0L, 0L,
                payment.getCurrencyCode()));
    }

    /**
     * 本次生效的渠道码：幂等重复时以<b>库内已记录</b>的渠道为准（首次那笔的真实渠道）。
     *
     * <p>回带权威渠道码的原因（Feature 028 / FR-027）：渠道身份记在
     * {@code channel_orders.channel_code}（{@code payments} 表无该列），调用方若回显
     * 自己请求里的 {@code channelCode}，在「不指定渠道、由 Router 选路」的场景下会得到
     * {@code null}——收银台与排障都会拿到错误信息。</p>
     *
     * <p><b>spec 041 / T16</b>：查询经门面 {@link ChannelGateway#recordedChannelCode}，
     * 本类不再持有渠道单仓储（那会让 Payment 直接读 ChannelOrder，违反 INV-003）。</p>
     */
    private String channelCodeOf(Payment payment, String routedChannelCode) {
        return channelGateway.recordedChannelCode(payment.getPaymentNo()).orElse(routedChannelCode);
    }

    /**
     * 支付结果（spec 041）：支付单 + **权威渠道码** + **可选付款链接**。
     *
     * <p>{@code channelCode} 是权威渠道口径——显式指定时即该值，自动选路时为 Router 决策结果，
     * 幂等重复时取首次落库的渠道。调用方（HTTP 响应 / 收银台）一律用它，
     * 不得回显请求里的原始 {@code channelCode}。</p>
     *
     * <p>{@code payUrl} 非空即「渠道已受理、买家尚未付款」（INV-6）：
     * 调用方把它透传给前端引导买家付款，<b>不落库</b>（INV-2）。
     * 它的来源由渠道网关决定（真实渠道凭证或演示收银台），本域不感知、也不得自行拼装。</p>
     */
    public record PayResult(Payment payment, String channelCode, String payUrl) {
    }

    /**
     * 解析本次支付的最终渠道码（FR-023 / FR-028）。
     *
     * <p>无 Router（兼容构造）时回落到「用调用方给的 code，缺省 MOCK」——保持旧行为；
     * 有 Router 时走路由（显式优先 / 自动选路 / 可用性判定）。两条分支都由门面
     * {@link ChannelGateway#route} 承载（spec 037 / FR-007）。</p>
     */
    private String resolveChannelCode(CreatePaymentCommand cmd) {
        // spec 037 / T4：选路经门面——无 Router 时门面内部回落「用调用方给的 code，缺省 MOCK」，
        // 与改造前本方法的兼容分支逐字等价（NFR-2）。
        return channelGateway.route(
                new ChannelRouteContext(cmd.amountMinor(), cmd.currencyCode(), cmd.channelCode()));
    }

    /** 按业务单号查询（对外 GET / 跨服务引用一律用 paymentNo，ADR-0063）。 */
    public Payment getPaymentByNo(String paymentNo) {
        return paymentRepository.findByPaymentNo(paymentNo)
                .orElseThrow(() -> BizException.of(ErrorCodes.NOT_FOUND, "payment not found: " + paymentNo));
    }

    /**
     * 支付单查询（spec 041 / FR-022）：按 {@code paymentNo} 与 / 或 {@code transactionId} 寻址。
     *
     * <h3>为什么废除「数值 id 或 paymentNo」的双轨</h3>
     * <p>改造前 {@code getPaymentByRef(ref)} 用「字符串是否全数字」猜调用方传的是主键还是业务单号。
     * 这是典型的<b>靠数据形态猜语义</b>：既违反 ADR-0063（跨系统标识一律业务单号、禁止数值 ID），
     * 又让 {@code PM} 前缀单号之外的任何输入都变成一次盲猜。实测 6 个调用点<b>全部</b>传业务单号，
     * 该分支零调用，纯属历史灰度残留。</p>
     *
     * <p>新口径：
     * <ul>
     *   <li>单传 {@code paymentNo} → 按支付单号查；</li>
     *   <li>单传 {@code transactionId} → 按交易单号查（一交易多支付单时返回最近一笔）；</li>
     *   <li>两者都传 → 先按 {@code paymentNo} 查，再校验其 {@code transactionId} 是否一致，
     *       不一致抛 {@code 400 INVALID_ARGUMENT}（不做「忽略其中一个」的静默降级，INV-8）；</li>
     *   <li>两者都空 → 抛 {@code 400 INVALID_ARGUMENT}。</li>
     * </ul>
     */
    public Payment queryPayment(String paymentNo, String transactionId) {
        boolean hasPaymentNo = paymentNo != null && !paymentNo.isBlank();
        boolean hasTransactionId = transactionId != null && !transactionId.isBlank();
        if (!hasPaymentNo && !hasTransactionId) {
            throw BizException.of(ErrorCodes.INVALID_ARGUMENT,
                    "paymentNo or transactionId is required");
        }
        if (!hasPaymentNo) {
            return paymentRepository.findByTransactionId(transactionId)
                    .orElseThrow(() -> BizException.of(ErrorCodes.NOT_FOUND,
                            "payment not found for transactionId: " + transactionId));
        }
        Payment payment = getPaymentByNo(paymentNo);
        if (hasTransactionId && !transactionId.equals(payment.getTransactionId())) {
            throw BizException.of(ErrorCodes.INVALID_ARGUMENT,
                    "paymentNo " + paymentNo + " does not belong to transactionId " + transactionId);
        }
        return payment;
    }

    /** 支付真正迁移到终态/未知后记录业务指标与资金审计（fire-and-forget，不改变控制流）。 */
    private void recordTransition(Payment payment, PaymentStatus fromStatus, ChannelPayStatus status) {
        String action = switch (status) {
            case SUCCESS -> "payment.succeeded";
            case FAILURE -> "payment.failed";
            case UNKNOWN -> "payment.unknown";
        };
        PaymentStatus toStatus = PaymentResultApplier.terminalStatusOf(status);
        metrics.counter(action, 1.0, "module", MODULE);
        auditLogger.audit(action, payment.getIdempotencyKey(), payment.getAmountMinor(),
                payment.getCurrencyCode(), fromStatus.name(), toStatus.name(), "payment",
                String.valueOf(payment.getId()));
    }
}
