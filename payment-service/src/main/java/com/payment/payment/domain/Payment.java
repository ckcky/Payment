package com.payment.payment.domain;

import com.payment.common.core.error.BizException;
import com.payment.common.core.error.ErrorCodes;
import com.payment.common.core.id.BusinessNoType;
import com.payment.common.core.id.BusinessNos;

import java.time.Instant;
import java.util.Objects;

/**
 * 支付聚合：平台侧的支付意图与平台状态。
 *
 * <p>只保存平台支付意图（Transaction 引用、金额、币种、幂等键）与平台状态，不保存渠道内部状态。
 * 金额一律最小货币单位（long）。</p>
 *
 * <p>状态机关键不变量：终态成功不能被后到的失败回调覆盖；对称地，终态失败也不被后到的成功覆盖。
 * 终态（SUCCEEDED/FAILED/CLOSED）吸收一切迟到的冲突结果（返回 {@code false}，不触发事件），
 * 只有「真正发生了状态迁移」才返回 {@code true}（用于决定是否发布领域事件）。</p>
 */
public class Payment {

    private Long id;
    /** 业务单号（PM + 雪花，ADR-0062）。跨系统关联一律用业务单号（ADR-0063）：orderNo 关联订单，数值 id 仅本服务内部使用。 */
    private String paymentNo;
    /** 乐观锁并发令牌：由仓储读写，保护并发状态迁移不被覆盖。 */
    private Integer version;
    private final String transactionId;
    private final String orderNo;
    private final String userId;
    /** 商户号（spec 031 / §13，H11 前置收编）：PAYMENT_CAPTURE 事件解析商户应付账户的事实锚；历史行为 NULL。 */
    private String merchantId;
    private final long amountMinor;
    private final String currencyCode;
    private final String idempotencyKey;
    /** 同一交易内的支付尝试序号（1 起）：一交易多支付单时区分各支付单，并参与幂等键（Feature 015）。 */
    private int attemptSeq = 1;
    private PaymentStatus status = PaymentStatus.PENDING;
    /**
     * 当前渠道单的<b>业务单号</b>（{@code CH}+雪花，spec 037 / FR-001）。
     *
     * <p><b>spec 041 / T16+T20</b>：原为 {@code Long currentAttemptId}——{@code channel_orders.id}
     * 这个数据库自增<b>数值主键</b>。它跨出了 payment 域（写进 {@code payments} 表，
     * 又被 payment 侧当成「当前渠道单」的句柄去反查渠道域），违反 ADR-0063
     * 「跨系统标识一律业务单号，禁止数值 ID」。改为业务单号后，payment 记的是渠道域
     * 自己声明的对外身份，两个库的自增值不再是隐式契约。</p>
     */
    private String currentChannelNo;
    private String failureReason;
    /** UNKNOWN 主动查询累计次数（spec US2 / ADR-0003），达上限停止自动查询转人工/对账。 */
    private int queryAttempts;
    /** 进入 UNKNOWN 的时刻，用于度量真实收敛时长（spec US5 / ADR-0015）。 */
    private Instant enteredUnknownAt;

    public Payment(String transactionId, String orderNo, String userId, long amountMinor,
                   String currencyCode, String idempotencyKey) {
        this.transactionId = Objects.requireNonNull(transactionId, "transactionId");
        this.orderNo = Objects.requireNonNull(orderNo, "orderNo");
        this.userId = Objects.requireNonNull(userId, "userId");
        if (amountMinor <= 0) {
            throw BizException.of(ErrorCodes.AMOUNT_INVARIANT_VIOLATION, "payment amount must be > 0");
        }
        this.amountMinor = amountMinor;
        this.currencyCode = Objects.requireNonNull(currencyCode, "currencyCode");
        this.idempotencyKey = Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        this.paymentNo = BusinessNos.of(BusinessNoType.PAYMENT);
    }

    /**
     * 持久化重建：用历史状态/渠道尝试信息还原聚合，绕过创建期状态机（不改变业务规则）。
     */
    public static Payment rehydrate(Long id, String paymentNo, String transactionId, String orderNo, String userId,
                                    long amountMinor, String currencyCode, String idempotencyKey,
                                    PaymentStatus status, String currentChannelNo, String failureReason,
                                    int queryAttempts, Instant enteredUnknownAt, Integer version, int attemptSeq,
                                    String merchantId) {
        Payment payment = new Payment(transactionId, orderNo, userId, amountMinor, currencyCode, idempotencyKey);
        payment.id = id;
        payment.paymentNo = paymentNo;
        payment.merchantId = merchantId;
        payment.status = status;
        payment.currentChannelNo = currentChannelNo;
        payment.failureReason = failureReason;
        payment.queryAttempts = queryAttempts;
        payment.enteredUnknownAt = enteredUnknownAt;
        payment.version = version;
        payment.attemptSeq = attemptSeq;
        return payment;
    }

    // ---- 状态机（唯一状态变更入口）----

    /**
     * PENDING → PROCESSING，记录当前渠道单（spec 041：记<b>业务单号</b>，不再记数值主键）。
     *
     * <p>状态机语义不变：仍只允许从 {@code PENDING} 出发，仍由这一步把支付单推进到
     * {@code PROCESSING}——变的只是「指向渠道单」用的标识类型（ADR-0063）。</p>
     */
    public void start(String channelNo) {
        requireStatus(PaymentStatus.PENDING, "start");
        this.currentChannelNo = Objects.requireNonNull(channelNo, "channelNo");
        this.status = PaymentStatus.PROCESSING;
    }

    /** PROCESSING/UNKNOWN → SUCCEEDED。终态冲突被吸收（返回 false）。 */
    public boolean succeed() {
        return transitionTo(PaymentStatus.SUCCEEDED, "succeed", PaymentStatus.PROCESSING, PaymentStatus.UNKNOWN);
    }

    /** PROCESSING/UNKNOWN → FAILED。终态冲突被吸收（返回 false）。 */
    public boolean fail(String reason) {
        boolean changed = transitionTo(PaymentStatus.FAILED, "fail", PaymentStatus.PROCESSING, PaymentStatus.UNKNOWN);
        if (changed) {
            this.failureReason = reason;
        }
        return changed;
    }

    /** PROCESSING → UNKNOWN。终态冲突被吸收（返回 false）。进入未知的时刻用于度量收敛时长。 */
    public boolean markUnknown(String reason) {
        boolean changed = transitionTo(PaymentStatus.UNKNOWN, "markUnknown", PaymentStatus.PROCESSING);
        if (changed) {
            this.failureReason = reason;
            this.enteredUnknownAt = Instant.now();
        }
        return changed;
    }

    /** SUCCEEDED/FAILED → CLOSED。 */
    public void close() {
        if (status == PaymentStatus.SUCCEEDED || status == PaymentStatus.FAILED) {
            this.status = PaymentStatus.CLOSED;
            return;
        }
        throw BizException.of(ErrorCodes.STATE_TRANSITION_VIOLATION,
                "illegal close from " + this.status);
    }

    /**
     * 订单已取消 → 关闭支付（spec 029 / FR-301 / T49）：PENDING / PROCESSING / UNKNOWN → CLOSED，
     * 拒收后续渠道回调（CLOSED 为终态，{@code transitionTo} 吸收迟到结果）。
     *
     * <p>已 SUCCEEDED 的支付单不关闭（钱已收：事实不回滚，由 order 侧走 surplus 原路退回）；
     * 已 CLOSED 幂等吸收。返回是否发生迁移。</p>
     */
    public boolean closeByOrderCancelled() {
        if (status == PaymentStatus.CLOSED) {
            return false; // 幂等重复
        }
        if (status == PaymentStatus.SUCCEEDED) {
            // 钱已收，不可关闭；多收由 order 侧 surplus 退款处置（INV-1 事实不回滚）
            return false;
        }
        this.status = PaymentStatus.CLOSED;
        this.failureReason = "order cancelled";
        return true;
    }

    private boolean transitionTo(PaymentStatus target, String op, PaymentStatus... from) {
        if (status == target) {
            return false; // 幂等重复
        }
        for (PaymentStatus s : from) {
            if (status == s) {
                this.status = target;
                return true;
            }
        }
        // 终态（SUCCEEDED/FAILED/CLOSED）吸收迟到冲突结果；PENDING 必须 start 先行。
        if (isTerminal()) {
            return false;
        }
        throw BizException.of(ErrorCodes.STATE_TRANSITION_VIOLATION,
                "illegal " + op + " from " + this.status);
    }

    private boolean isTerminal() {
        return status == PaymentStatus.SUCCEEDED
                || status == PaymentStatus.FAILED
                || status == PaymentStatus.CLOSED;
    }

    private void requireStatus(PaymentStatus expected, String op) {
        if (this.status != expected) {
            throw BizException.of(ErrorCodes.STATE_TRANSITION_VIOLATION,
                    "illegal " + op + " from " + this.status + " (expected " + expected + ")");
        }
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getPaymentNo() {
        return paymentNo;
    }

    public Long getId() {
        return id;
    }

    public Integer getVersion() {
        return version;
    }

    public void setVersion(Integer version) {
        this.version = version;
    }

    public String getTransactionId() {
        return transactionId;
    }

    public String getOrderNo() {
        return orderNo;
    }

    public String getUserId() {
        return userId;
    }

    public String getMerchantId() {
        return merchantId;
    }

    /** 创建时点由命令携带写入（订单域事实）；写入后本聚合内不再变更。 */
    public void withMerchantId(String merchantId) {
        this.merchantId = merchantId;
    }

    public long getAmountMinor() {
        return amountMinor;
    }

    public String getCurrencyCode() {
        return currencyCode;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public int getAttemptSeq() {
        return attemptSeq;
    }

    public PaymentStatus getStatus() {
        return status;
    }

    /** 当前渠道单业务单号（{@code CH}+雪花）；未开单时为 {@code null}。 */
    public String getCurrentChannelNo() {
        return currentChannelNo;
    }

    public String getFailureReason() {
        return failureReason;
    }

    /** 记录一次主动查询尝试（spec US2 / ADR-0003）。 */
    public void recordQueryAttempt() {
        this.queryAttempts++;
    }

    public int getQueryAttempts() {
        return queryAttempts;
    }

    public Instant getEnteredUnknownAt() {
        return enteredUnknownAt;
    }
}
