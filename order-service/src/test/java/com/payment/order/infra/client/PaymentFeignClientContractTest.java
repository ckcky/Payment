package com.payment.order.infra.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.PostMapping;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * order-service → payment-service 的 Feign 路径契约（spec 041 / T22 / FR-011）。
 *
 * <h3>为什么需要这一层测试</h3>
 * <p>Feign 客户端的路径是<b>字符串注解</b>——改错了既不会编译报错，也不会让本服务的任何单测变红：
 * 请求要等到真的打到 payment-service 才会 404。041 把支付创建端点由 {@code POST /payments/pay}
 * 一次性替换为 {@code POST /api/payments}（ADR-0084 决策 3），并明令<b>不保留转发 / 别名 /
 * {@code @Deprecated} 兼容层</b>，因此调用方必须同步、且必须被钉住。</p>
 *
 * <p>本测试用<b>反射读注解</b>而非文本 grep：改个常量别名不该能绕过门禁。</p>
 */
class PaymentFeignClientContractTest {

    /** 方法名 → 期望的 HTTP 路径。041 权威端点表 + B3 保留项。 */
    private static final Map<String, String> EXPECTED_PATHS = Map.of(
            "createPayment", "/api/payments",
            "refund", "/internal/payments/refund-command");

    @Test
    @DisplayName("FR-011：支付创建改打 POST /api/payments；退款命令仍打 B3 的 /internal/payments/refund-command")
    void pathsMatchTheAuthoritativeEndpointTable() {
        Map<String, String> actual = declaredPostPaths();

        assertThat(actual)
                .as("PaymentFeignClient 的每条出向路径都必须与 payment-service 的权威端点表一致")
                .containsExactlyInAnyOrderEntriesOf(EXPECTED_PATHS);
    }

    @Test
    @DisplayName("ADR-0084 决策 3：旧路径 /payments/pay 不得以任何形式残留")
    void legacyPathIsGone() {
        assertThat(declaredPostPaths().values())
                .as("一次性替换，不创建转发、别名或 @Deprecated 兼容层")
                .doesNotContain("/payments/pay", "/payments");
    }

    @Test
    @DisplayName("FR-011：两个方法都标注了 @PostMapping（漏注解的 Feign 方法会在启动期才炸）")
    void everyGatewayMethodIsMapped() {
        for (Method method : PaymentFeignClient.class.getDeclaredMethods()) {
            assertThat(method.getAnnotation(PostMapping.class))
                    .as("%s 缺少 @PostMapping —— Feign 只在启动期才报错，编译与单测都不会发现",
                            method.getName())
                    .isNotNull();
        }
    }

    /** 本接口自己声明的 {@code @PostMapping} 路径（方法名 → 路径）。 */
    private static Map<String, String> declaredPostPaths() {
        Map<String, String> paths = new LinkedHashMap<>();
        for (Method method : PaymentFeignClient.class.getDeclaredMethods()) {
            PostMapping mapping = method.getAnnotation(PostMapping.class);
            if (mapping != null && mapping.value().length > 0) {
                paths.put(method.getName(), mapping.value()[0]);
            }
        }
        return paths;
    }
}
