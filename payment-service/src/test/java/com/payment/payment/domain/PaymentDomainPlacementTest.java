package com.payment.payment.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Payment 域<b>聚合与仓储端口的归属</b>（spec 041 / T14 / migration-map §1.4 / FR-001）。
 *
 * <h3>为什么「归属」需要被钉住</h3>
 * <p>T14 做的事在<b>行为上是零变化</b>的：{@code PendingPosting} 与限额一族（{@code UserPaymentLimit} /
 * {@code LimitUsage} / {@code LimitOperation} / {@code LimitPeriod} / {@code LimitOperationType} /
 * {@code LimitExceededException} 及其三个 Repository 端口）从
 * {@code com.payment.posting.domain} 与 {@code com.payment.payment.limit.domain}
 * 迁入 {@code com.payment.payment.domain}。既然行为没变，<b>任何行为测试都无法证明这次迁移发生过</b>——
 * 包名是编译期事实，跑一万条业务用例也不会发现「它其实还在旧包里」。</p>
 *
 * <p>而归属恰恰是本 Feature 的验收对象：FR-001 要求「全部生产源码归入 Payment 或 Channel 及其四层目录，
 * 不得保留历史散落包」。所以必须有一条<b>直接读包名</b>的断言。
 * 改造前本类三条断言全红（{@code PendingPosting} 报 {@code com.payment.posting.domain}、
 * 限额一族报 {@code com.payment.payment.limit.domain}），改完转绿——这就是 T14 的红→绿。</p>
 *
 * <h3>为什么不在这里做穷尽扫描</h3>
 * <p>「{@code payment/domain} 里不许出现任何依赖外层的东西」这类<b>穷尽</b>门禁属于
 * T25 的 ArchUnit 规则（那里能拿到全部 {@code target/classes} 并配阳性对照）。
 * 本类只钉 T14 自己搬动了什么，不重复造那套机器。</p>
 */
class PaymentDomainPlacementTest {

    private static final String PAYMENT_DOMAIN = "com.payment.payment.domain";

    @Test
    @DisplayName("PendingPosting 聚合与仓储端口归属 payment/domain（原 com.payment.posting.domain）")
    void pendingPostingBelongsToPaymentDomain() {
        assertThat(List.of(PendingPosting.class, PendingPostingRepository.class))
                .as("挂账是 Payment 的操作切片，不是独立域（ADR-0084 决策 1）")
                .allMatch(type -> PAYMENT_DOMAIN.equals(type.getPackageName()));
    }

    @Test
    @DisplayName("限额聚合、值对象与仓储端口归属 payment/domain（原 payment/limit/domain）")
    void limitAggregatesBelongToPaymentDomain() {
        List<Class<?>> limitDomainTypes = List.of(
                UserPaymentLimit.class,
                UserPaymentLimitRepository.class,
                LimitUsage.class,
                LimitUsageRepository.class,
                LimitOperation.class,
                LimitOperationRepository.class,
                LimitOperationType.class,
                LimitPeriod.class,
                LimitExceededException.class);

        assertThat(limitDomainTypes)
                .as("旁路包 payment/limit 的领域部分必须收进 payment/domain（FR-001）")
                .allMatch(type -> PAYMENT_DOMAIN.equals(type.getPackageName()));
    }

    @Test
    @DisplayName("Payment / Refund 一族原地不动：状态机语义不变（spec §8 硬约束）")
    void paymentAndRefundAggregatesStayPut() {
        List<Class<?>> coreDomainTypes = List.of(
                Payment.class,
                PaymentRepository.class,
                PaymentStatus.class,
                Refund.class,
                RefundRepository.class,
                RefundStatus.class,
                RefundItem.class,
                RefundDecision.class,
                RefundPolicy.class);

        assertThat(coreDomainTypes)
                .as("本 Feature 只改归属，不改状态枚举与合法迁移（发现必须改 ⇒ 停工另提 ADR）")
                .allMatch(type -> PAYMENT_DOMAIN.equals(type.getPackageName()));
    }
}
