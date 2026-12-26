package com.payment.reconciliation.infra.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.GetMapping;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * reconciliation-service → payment-service 的 facts 路径契约（spec 041 / T22 / FR-011）。
 *
 * <h3>为什么需要这一层测试</h3>
 * <p>两条只读事实端点由 Feign 的字符串注解决定，改错了既不编译报错、也不会让本服务的单测变红
 * ——要等对账真的拉数据时才 404（对账是**批处理**，错了会静默少拉一整个期间的事实）。
 * 041 把退款事实窗口由 {@code /internal/payments/refunds/confirmed-facts} 正名为
 * {@code /internal/refunds/confirmed-facts}：退款是 payment 域内的<b>操作切片</b>而非
 * payment 的子资源，前缀因此与支付事实（{@code /internal/payments/confirmed-facts}）平级。</p>
 *
 * <p>本测试用<b>反射读注解</b>而非文本 grep。</p>
 */
class FactsFeignClientContractTest {

    @Test
    @DisplayName("FR-011：支付事实仍打 /internal/payments/confirmed-facts（路径零变化）")
    void paymentFactsPathIsUnchanged() {
        assertThat(declaredGetPaths(PaymentFactsFeignClient.class))
                .containsExactly("/internal/payments/confirmed-facts");
    }

    @Test
    @DisplayName("FR-011：退款事实窗口正名为 /internal/refunds/confirmed-facts")
    void refundFactsPathIsRenamed() {
        assertThat(declaredGetPaths(RefundFactsFeignClient.class))
                .containsExactly("/internal/refunds/confirmed-facts");
    }

    @Test
    @DisplayName("ADR-0084 决策 3：旧退款事实前缀 /internal/payments/refunds/** 不得残留")
    void legacyRefundFactsPrefixIsGone() {
        assertThat(declaredGetPaths(RefundFactsFeignClient.class))
                .as("一次性替换，不创建转发、别名或 @Deprecated 兼容层")
                .noneMatch(path -> path.startsWith("/internal/payments/refunds"));
    }

    @Test
    @DisplayName("FR-011：两个 facts 客户端都绑定同一个 contextId 隔离配置（Feign 子上下文不得串味）")
    void bothClientsUseTheirOwnContextId() {
        assertThat(PaymentFactsFeignClient.class.getAnnotation(
                org.springframework.cloud.openfeign.FeignClient.class).contextId())
                .isEqualTo("paymentFactsClient");
        assertThat(RefundFactsFeignClient.class.getAnnotation(
                org.springframework.cloud.openfeign.FeignClient.class).contextId())
                .isEqualTo("refundFactsClient");
    }

    /** 本接口自己声明的 {@code @GetMapping} 路径。 */
    private static java.util.List<String> declaredGetPaths(Class<?> type) {
        java.util.List<String> paths = new java.util.ArrayList<>();
        for (Method method : type.getDeclaredMethods()) {
            GetMapping mapping = method.getAnnotation(GetMapping.class);
            if (mapping != null) {
                paths.addAll(java.util.Arrays.asList(mapping.value()));
            }
        }
        return paths;
    }
}
