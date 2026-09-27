package com.payment.payment.api;

import com.payment.payment.application.posting.PostingAdminService;
import com.payment.payment.application.posting.PostingAdminService.ReplayOutcome;
import com.payment.payment.application.posting.PostingAdminService.ReplayResult;
import com.payment.payment.domain.PendingPosting;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Payment 域接入层的<b>边界与端点</b>（spec 041 / T21 / FR-009、FR-011、FR-013、INV-010）。
 *
 * <h3>本类钉五件事</h3>
 * <ol>
 *   <li><b>依赖面（FR-009 / SC-009）</b>：{@code payment/api} 的每个 Controller，其字段与构造器参数
 *       不得出现<b>本域基础设施</b>（{@code com.payment.payment.infra..}）、
 *       <b>持久化端口</b>（{@code *Repository} / {@code *Mapper} / {@code *Entity}），
 *       也不得出现<b>渠道域实现</b>（{@code com.payment.channel..}）。判据用<b>反射实证</b>而非文本 grep：
 *       改个 import 别名不该能绕过门禁。改造前 {@code UnknownQueueController}、
 *       {@code PendingPostingAdminController}、{@code LimitController} 分别直接持
 *       {@code PaymentRepository} / {@code PendingPostingRepository} / {@code UserPaymentLimitRepository}。</li>
 *   <li><b>端点表（ADR-0084 决策 3）</b>：每个域 Controller 的路径集合<b>精确等于</b>权威端点表
 *       ——既防漏迁，也防「顺手多加一个」。用 {@code containsExactlyInAnyOrder} 而非 {@code contains}。</li>
 *   <li><b>旧端点不得残留（FR-013）</b>：{@code /payments/pay}、{@code /internal/payments/query-amount}、
 *       {@code /internal/payments/refund-attempt}、{@code /internal/payments/refunds/confirmed-facts}
 *       一律<b>不得以任何形式保留</b>（ADR-0084 决策 3：不创建转发 / 别名 / {@code @Deprecated} 兼容层）。</li>
 *   <li><b>业务单号寻址（ADR-0063 / B9）</b>：台账重放以 {@code {idempotencyKey}} 寻址，
 *       全接入层<b>不得</b>出现 {@code {id}} 这类数值主键路径段。</li>
 *   <li><b>运维端点开关与状态映射（B7 / B8）</b>：{@code GET /internal/payments/unknown} 带
 *       「默认开启、可生产关闭」的开关；{@code /internal/limits/**} 四条路径零变化；
 *       重放的 404 / 409 / 200 三档与改造前逐字一致。</li>
 * </ol>
 *
 * <h3>为什么需要这一层测试</h3>
 * <p>被删除的三个旧 Controller 在域内单测里是绿的（重放规则、查询口径本身没变），
 * 它们的缺陷<b>只在接入层形状上</b>——没有任何一个既有测试在看「Controller 手里握着什么」、
 * 「HTTP 路径长什么样」。域内单测永远发现不了「Controller 直连仓储」与「旧路径仍在册」。</p>
 */
class PaymentApiBoundaryTest {

    /** {@code payment/api} 的全部 Controller：接入层依赖面的收口主体。 */
    private static final List<Class<?>> API_CONTROLLERS = List.of(
            PaymentController.class,
            RefundController.class,
            FactsController.class,
            LimitController.class,
            PendingPostingAdminController.class,
            UnknownQueueController.class);

    private static final String REPLAY_PATH = "/internal/payments/pending-postings/{idempotencyKey}/replay";

    private PostingAdminService adminService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        adminService = mock(PostingAdminService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(
                new PendingPostingAdminController(adminService)).build();
    }

    // ---- ① 依赖面（FR-009 / SC-009） ----

    @Test
    @DisplayName("FR-009：payment/api 的 Controller 字段与构造器参数不得出现本域 infra 类型")
    void controllersHoldNoInfrastructure() {
        for (Class<?> type : API_CONTROLLERS) {
            assertThat(heldTypes(type))
                    .as("%s 不得持有 com.payment.payment.infra.. —— 接入层要经应用门面进入领域（FR-009）",
                            type.getSimpleName())
                    .noneMatch(held -> held.getName().startsWith("com.payment.payment.infra"));
        }
    }

    @Test
    @DisplayName("FR-009：Controller 不得持有 Repository / Mapper / Entity（持久化端口不跨接入层）")
    void controllersHoldNoPersistencePorts() {
        for (Class<?> type : API_CONTROLLERS) {
            assertThat(heldTypes(type))
                    .as("%s 不得直接持持久化端口 —— 编排属应用层（SC-009）", type.getSimpleName())
                    .noneMatch(held -> {
                        String simple = held.getSimpleName();
                        return simple.endsWith("Repository")
                                || simple.endsWith("Mapper")
                                || simple.endsWith("Entity");
                    });
        }
    }

    @Test
    @DisplayName("FR-009：Controller 不得持有渠道域实现（跨域只经 ChannelGateway 端口）")
    void controllersHoldNoChannelDomainTypes() {
        for (Class<?> type : API_CONTROLLERS) {
            assertThat(heldTypes(type))
                    .as("%s 不得持有 com.payment.channel.. —— Payment→Channel 只许经共享契约（FR-007）",
                            type.getSimpleName())
                    .noneMatch(held -> held.getName().startsWith("com.payment.channel"));
        }
    }

    // ---- ② 端点表（ADR-0084 决策 3） ----

    @Test
    @DisplayName("支付端点 = 权威表四条（POST/GET /api/payments、/{paymentNo}、/{paymentNo}/resolve）")
    void paymentEndpointsAreExactlyTheAuthoritativeSet() {
        assertThat(allPaths(PaymentController.class))
                .containsExactlyInAnyOrder(
                        "/api/payments",
                        "/api/payments/{paymentNo}",
                        "/api/payments/{paymentNo}/resolve");
    }

    @Test
    @DisplayName("退款端点 = 权威表三条 + B3 保留的 /internal/payments/refund-command")
    void refundEndpointsAreExactlyTheAuthoritativeSet() {
        assertThat(allPaths(RefundController.class))
                .as("B3 的 refund-command 承载 ADR-0067 的 TXRF/PMRF 双层互记语义，路径与契约逐字保留")
                .containsExactlyInAnyOrder(
                        "/api/payments/{paymentNo}/refunds",
                        "/api/refunds/{refundNo}",
                        "/api/refunds/{refundNo}/resolve",
                        "/internal/payments/refund-command");
    }

    @Test
    @DisplayName("事实端点 = /internal/payments/confirmed-facts + /internal/refunds/confirmed-facts")
    void factsEndpointsAreExactlyTheAuthoritativeSet() {
        assertThat(allPaths(FactsController.class))
                .as("退款事实窗口由 /internal/payments/refunds/confirmed-facts 正名为 /internal/refunds/confirmed-facts")
                .containsExactlyInAnyOrder(
                        "/internal/payments/confirmed-facts",
                        "/internal/refunds/confirmed-facts");
    }

    // ---- ③ 旧端点不得残留（FR-013 / ADR-0084 决策 3） ----

    @Test
    @DisplayName("FR-013：旧端点不得以任何形式保留（无别名 / 兼容层）")
    void legacyEndpointsAreGone() {
        List<String> allPaths = new ArrayList<>();
        for (Class<?> type : API_CONTROLLERS) {
            allPaths.addAll(allPaths(type));
        }

        assertThat(allPaths)
                .as("ADR-0084 决策 3：一次性替换，不创建转发、别名或 @Deprecated 兼容层")
                .doesNotContain(
                        "/payments/pay",
                        "/internal/payments/query-amount",
                        "/internal/payments/refund-attempt",
                        "/internal/payments/refunds/confirmed-facts",
                        "/internal/payments/{paymentNo}/channel-callback",
                        "/internal/refunds/{refundNo}/channel-callback")
                .noneMatch(p -> p.startsWith("/internal/payments/refunds"))
                .noneMatch(p -> p.endsWith("/channel-callback"));
    }

    @Test
    @DisplayName("B7：GET /internal/payments/unknown 保留（runbook 与告警规则的排障入口）")
    void unknownQueueEndpointRemains() {
        assertThat(allPaths(UnknownQueueController.class))
                .containsExactly("/internal/payments/unknown");
    }

    // ---- ④ 业务单号寻址（ADR-0063 / B9） ----

    @Test
    @DisplayName("B9：台账重放以 {idempotencyKey} 寻址，接入层不得出现数值 {id} 路径段")
    void replayIsAddressedByIdempotencyKey() {
        assertThat(allPaths(PendingPostingAdminController.class))
                .containsExactlyInAnyOrder(
                        "/internal/payments/pending-postings",
                        REPLAY_PATH);

        List<String> allPaths = new ArrayList<>();
        for (Class<?> type : API_CONTROLLERS) {
            allPaths.addAll(allPaths(type));
        }
        assertThat(allPaths)
                .as("ADR-0063：禁止数值主键跨 HTTP —— 全接入层不得出现 {id} 路径段")
                .noneMatch(p -> p.contains("{id}"));
    }

    // ---- ⑤ 运维端点开关与路径零变化（B7 / B8） ----

    @Test
    @DisplayName("B7：unknown 端点带「默认开启、可生产关闭」的开关（matchIfMissing = true）")
    void unknownQueueHasProductionSwitch() {
        ConditionalOnProperty annotation =
                UnknownQueueController.class.getAnnotation(ConditionalOnProperty.class);

        assertThat(annotation)
                .as("B7：只提供「生产可关闭」能力，默认必须开启（runbook 与 5 条告警规则依赖它）")
                .isNotNull();
        assertThat(annotation.name()).containsExactly("payment.ops.unknown-queue.enabled");
        assertThat(annotation.matchIfMissing())
                .as("matchIfMissing 必须为 true —— 缺省关闭会让排障入口在生产静默消失")
                .isTrue();
    }

    @Test
    @DisplayName("B8：/internal/limits/** 四条路径零变化（ADR-0071 的 ADR-0048 显式例外）")
    void limitEndpointsUnchanged() {
        assertThat(allPaths(LimitController.class))
                .containsExactlyInAnyOrder(
                        "/internal/limits/users/{userId}",
                        "/internal/limits/payments/{paymentNo}/operations",
                        "/internal/limits/diagnostics");
    }

    // ---- ⑥ 重放的 HTTP 状态映射（语义与改造前逐字一致） ----

    @Test
    @DisplayName("重放结论映射 HTTP：NOT_FOUND → 404、ALREADY_REPLAYED → 409、DONE → 200")
    void replayMapsOutcomeToHttpStatus() throws Exception {
        when(adminService.replay("Ledger:PM-1")).thenReturn(new ReplayOutcome(ReplayResult.NOT_FOUND, null));
        when(adminService.replay("Ledger:PM-2")).thenReturn(
                new ReplayOutcome(ReplayResult.ALREADY_REPLAYED, reposted("Ledger:PM-2")));
        when(adminService.replay("Ledger:PM-3")).thenReturn(
                new ReplayOutcome(ReplayResult.DONE, pending("Ledger:PM-3")));

        mockMvc.perform(post(REPLAY_PATH, "Ledger:PM-1")).andExpect(status().isNotFound());

        mockMvc.perform(post(REPLAY_PATH, "Ledger:PM-2"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.idempotencyKey").value("Ledger:PM-2"));

        mockMvc.perform(post(REPLAY_PATH, "Ledger:PM-3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.idempotencyKey").value("Ledger:PM-3"));
    }

    // ---- 工具：反射读接入层的「依赖面」与「端点面」 ----

    /** 字段类型 + 构造器参数类型（含继承来的，防止把违规藏在父类）。 */
    private static List<Class<?>> heldTypes(Class<?> type) {
        List<Class<?>> held = new ArrayList<>();
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                held.add(field.getType());
            }
        }
        for (Constructor<?> ctor : type.getDeclaredConstructors()) {
            held.addAll(Arrays.asList(ctor.getParameterTypes()));
        }
        return held;
    }

    /**
     * 本类声明的全部 HTTP 路径（类级 {@code @RequestMapping} 前缀 + 方法级映射）。
     *
     * <p><b>去重</b>：同一路径由多个方法映射（如 {@code GET}/{@code PUT}
     * {@code /internal/limits/users/{userId}}）只算一条——本类钉的是<b>端点集合</b>，
     * 不是「方法数」。</p>
     */
    private static List<String> allPaths(Class<?> type) {
        String prefix = "";
        RequestMapping classMapping = type.getAnnotation(RequestMapping.class);
        if (classMapping != null && classMapping.value().length > 0) {
            prefix = classMapping.value()[0];
        }
        Set<String> paths = new LinkedHashSet<>();
        for (Method method : type.getDeclaredMethods()) {
            String[] values = methodPaths(method);
            if (values == null) {
                continue;
            }
            if (values.length == 0) {
                paths.add(prefix);
            } else {
                for (String value : values) {
                    paths.add(prefix + value);
                }
            }
        }
        return new ArrayList<>(paths);
    }

    /** 方法级映射的路径数组；非映射方法返回 {@code null}（区分「无注解」与「注解无值」）。 */
    private static String[] methodPaths(Method method) {
        GetMapping get = method.getAnnotation(GetMapping.class);
        if (get != null) {
            return get.value();
        }
        PostMapping post = method.getAnnotation(PostMapping.class);
        if (post != null) {
            return post.value();
        }
        PutMapping put = method.getAnnotation(PutMapping.class);
        if (put != null) {
            return put.value();
        }
        DeleteMapping delete = method.getAnnotation(DeleteMapping.class);
        if (delete != null) {
            return delete.value();
        }
        PatchMapping patch = method.getAnnotation(PatchMapping.class);
        if (patch != null) {
            return patch.value();
        }
        RequestMapping request = method.getAnnotation(RequestMapping.class);
        if (request != null) {
            return request.value();
        }
        return null;
    }

    private static PendingPosting pending(String idempotencyKey) {
        return PendingPosting.rehydrate(1L, "LedgerPostingFailed", "LEDGER", "PM-3",
                idempotencyKey, "{}", "boom", 1, PendingPosting.PostingStatus.PENDING);
    }

    private static PendingPosting reposted(String idempotencyKey) {
        return PendingPosting.rehydrate(2L, "LedgerPostingFailed", "LEDGER", "PM-2",
                idempotencyKey, "{}", null, 1, PendingPosting.PostingStatus.REPOSTED);
    }
}
