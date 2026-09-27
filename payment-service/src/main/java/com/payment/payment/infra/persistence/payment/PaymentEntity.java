package com.payment.payment.infra.persistence.payment;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.payment.common.mybatis.BaseEntity;
import java.time.Instant;

/**
 * 支付持久化实体（PO）：仅承载 payments 表列，领域规则在 {@code domain.Payment}，映射由仓储完成。
 */
@TableName("payments")
public class PaymentEntity extends BaseEntity {

    /** 业务单号（PM + 雪花，ADR-0062）。 */
    private String paymentNo;
    private String transactionId;
    private String orderNo;
    private String userId;
    /** 商户号（spec 031 / §13）：PAYMENT_CAPTURE 记账事实锚；历史行 NULL。 */
    private String merchantId;
    /** 最小货币单位（BIGINT），禁止浮点。 */
    private Long amountMinor;
    private String currencyCode;
    /** 幂等键：数据库唯一约束兜底，杜绝并发重复扣款。 */
    private String idempotencyKey;
    /** 同一交易内支付尝试序号（1 起），一交易多支付单时区分各支付单（Feature 015）。 */
    private int attemptSeq = 1;
    /** 支付状态机枚举名（状态机逻辑在领域层，持久化只存枚举名）。 */
    private String status;
    /**
     * 当前渠道单的<b>业务单号</b>（{@code CH}+雪花，落库列 {@code payments.channel_no}）。
     *
     * <p><b>spec 041 / T16+T20</b>：原为 {@code Long currentAttemptId}——{@code channel_orders.id}
     * 这个数据库自增数值主键。跨域标识一律业务单号（ADR-0063），把自增主键写进 {@code payments}
     * 即违规。未开单时为 {@code null}。</p>
     *
     * <p>列名显式声明为 {@code channel_no}：字段名 {@code currentChannelNo} 按驼峰推导会得到
     * {@code current_channel_no}，与实际列名不符——那种错只在真库/内存库执行 SQL 时才暴露。</p>
     */
    @TableField("channel_no")
    private String currentChannelNo;
    private String failureReason;
    /** UNKNOWN 主动查询累计次数（spec US2 / ADR-0003）。 */
    private Integer queryAttempts;
    /** 进入 UNKNOWN 的时刻（spec US5 / ADR-0015），用于计算真实收敛时长。 */
    private Instant enteredUnknownAt;

    public String getPaymentNo() {
        return paymentNo;
    }

    public void setPaymentNo(String paymentNo) {
        this.paymentNo = paymentNo;
    }

    public String getTransactionId() {
        return transactionId;
    }

    public void setTransactionId(String transactionId) {
        this.transactionId = transactionId;
    }

    public String getOrderNo() {
        return orderNo;
    }

    public void setOrderNo(String orderNo) {
        this.orderNo = orderNo;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getMerchantId() {
        return merchantId;
    }

    public void setMerchantId(String merchantId) {
        this.merchantId = merchantId;
    }

    public Long getAmountMinor() {
        return amountMinor;
    }

    public void setAmountMinor(Long amountMinor) {
        this.amountMinor = amountMinor;
    }

    public String getCurrencyCode() {
        return currencyCode;
    }

    public void setCurrencyCode(String currencyCode) {
        this.currencyCode = currencyCode;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public void setIdempotencyKey(String idempotencyKey) {
        this.idempotencyKey = idempotencyKey;
    }

    public int getAttemptSeq() {
        return attemptSeq;
    }

    public void setAttemptSeq(int attemptSeq) {
        this.attemptSeq = attemptSeq;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getCurrentChannelNo() {
        return currentChannelNo;
    }

    public void setCurrentChannelNo(String currentChannelNo) {
        this.currentChannelNo = currentChannelNo;
    }

    public String getFailureReason() {
        return failureReason;
    }

    public void setFailureReason(String failureReason) {
        this.failureReason = failureReason;
    }

    public Integer getQueryAttempts() {
        return queryAttempts;
    }

    public void setQueryAttempts(Integer queryAttempts) {
        this.queryAttempts = queryAttempts;
    }

    public Instant getEnteredUnknownAt() {
        return enteredUnknownAt;
    }

    public void setEnteredUnknownAt(Instant enteredUnknownAt) {
        this.enteredUnknownAt = enteredUnknownAt;
    }
}
