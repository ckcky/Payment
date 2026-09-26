package com.payment.channel.api;

import com.payment.channel.application.ChannelAdminService;
import com.payment.channel.application.ChannelAdminService.AvailabilityOverride;
import com.payment.channel.application.ChannelAdminService.ChannelEntry;
import com.payment.channel.application.ChannelAdminService.ChannelRoutingSnapshot;
import com.payment.channel.application.ChannelAdminService.ExcludedEntry;
import com.payment.channel.application.ChannelAdminService.RoutePreview;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 渠道域接入层的<b>边界与端点</b>（spec 041 / T13 / FR-009、FR-011、INV-010）。
 *
 * <h3>本类钉三件事</h3>
 * <ol>
 *   <li><b>依赖面（FR-009）</b>：{@code channel/api} 的每个 Controller，其字段与构造器参数
 *       不得出现<b>渠道基础设施</b>（{@code com.payment.channel.infra..}）。改造前
 *       {@code ChannelAdminController} 直接持 {@code RoutingProperties} 与
 *       {@code ConfiguredChannelRouter}——「路由配置怎么解读」因此有两个解释处。
 *       判据用<b>反射实证</b>而非文本 grep：改个 import 别名不该能绕过门禁。</li>
 *   <li><b>端点口径（B6 / FR-011）</b>：演示期可用性开关已改名
 *       {@code POST /internal/channels/{channelCode}/availability}；
 *       旧 {@code /internal/channels/{code}/status} <b>不得以任何形式保留</b>
 *       （ADR-0084 决策 3：不创建转发 / 别名 / {@code @Deprecated} 兼容层）。
 *       同时钉住两条只读端点仍在册。</li>
 *   <li><b>单请求单入口（FR-009 / INV-010）</b>：一次 GET 只委托<b>一个</b>门面方法，
 *       且查询<b>绝不</b>触发可用性覆盖——GET 零副作用是资金安全红线：
 *       「顺手把渠道置 DOWN」如果藏在查询里，排障动作本身就会改路由。</li>
 * </ol>
 *
 * <h3>为什么需要这一层测试</h3>
 * <p>被删除的旧 {@code ChannelAdminController} 版本在域内单测里是绿的（路由规则本身没变），
 * 它的缺陷<b>只在接入层形状上</b>——没有任何一个既有测试在看「Controller 手里握着什么」。
 * 本类补上这一面。</p>
 */
class ChannelApiBoundaryTest {

    private static final String AVAILABILITY_PATH = "/internal/channels/{channelCode}/availability";
    private static final String LEGACY_STATUS_PATH = "/internal/channels/{code}/status";

    /** {@code channel/api} 的全部 Controller：接入层依赖面的收口主体。 */
    private static List<Class<?>> apiControllers() {
        return List.of(
                ChannelAdminController.class,
                ChannelAvailabilityController.class,
                ChannelOrderController.class,
                ChannelPluginCallbackController.class);
    }

    private RecordingAdminService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = new RecordingAdminService();
        mockMvc = MockMvcBuilders.standaloneSetup(
                new ChannelAdminController(service),
                new ChannelAvailabilityController(service)).build();
    }

    // ---- ① 依赖面（FR-009） ----

    @Test
    @DisplayName("FR-009：channel/api 的 Controller 字段与构造器参数不得出现渠道 infra 类型")
    void controllersHoldNoChannelInfrastructure() {
        for (Class<?> type : apiControllers()) {
            assertThat(heldTypes(type))
                    .as("%s 不得持有 com.payment.channel.infra.. —— 接入层要经应用门面进入领域（FR-009）",
                            type.getSimpleName())
                    .noneMatch(held -> held.getName().startsWith("com.payment.channel.infra"));
        }
    }

    @Test
    @DisplayName("FR-009：渠道管理 Controller 的唯一协作者是本域应用门面")
    void adminControllerDependsOnlyOnTheApplicationFacade() {
        for (Class<?> type : List.of(ChannelAdminController.class, ChannelAvailabilityController.class)) {
            assertThat(heldTypes(type))
                    .as("%s 只应依赖 ChannelAdminService", type.getSimpleName())
                    .containsOnly(ChannelAdminService.class);
        }
    }

    // ---- ② 端点口径（B6 / FR-011） ----

    @Test
    @DisplayName("B6：可用性开关已改名为 /internal/channels/{channelCode}/availability")
    void availabilityEndpointIsRenamed() {
        assertThat(mappedPaths(ChannelAvailabilityController.class))
                .as("改名后的端点必须在册")
                .containsExactly(AVAILABILITY_PATH);
    }

    @Test
    @DisplayName("B6：旧 /internal/channels/{code}/status 不得以任何形式保留（无别名/兼容层）")
    void legacyStatusEndpointIsGone() {
        List<String> allPaths = new ArrayList<>();
        for (Class<?> type : apiControllers()) {
            allPaths.addAll(mappedPaths(type));
        }

        assertThat(allPaths)
                .as("ADR-0084 决策 3：旧端点一次性替换，不创建转发、别名或 @Deprecated 兼容层")
                .doesNotContain(LEGACY_STATUS_PATH)
                .noneMatch(p -> p.endsWith("/status"));
    }

    @Test
    @DisplayName("FR-044 / FR-045：两条只读路由端点仍在册")
    void readOnlyRoutingEndpointsRemain() {
        assertThat(mappedPaths(ChannelAdminController.class))
                .containsExactlyInAnyOrder("/internal/channels", "/internal/channels/route-preview");
    }

    // ---- ③ 单请求单入口 + GET 零副作用（FR-009 / INV-010） ----

    @Test
    @DisplayName("INV-010：GET 只读查询零副作用——绝不触发可用性覆盖")
    void getQueriesAreSideEffectFree() throws Exception {
        mockMvc.perform(get("/internal/channels")).andExpect(status().isOk());
        mockMvc.perform(get("/internal/channels/route-preview")).andExpect(status().isOk());

        assertThat(service.overrideCalls)
                .as("GET 不得改路由输入：排障动作本身不能成为状态变更（INV-010）")
                .isZero();
        assertThat(service.snapshotCalls).isEqualTo(1);
        assertThat(service.previewCalls).isEqualTo(1);
    }

    @Test
    @DisplayName("FR-009：一次请求只委托一个门面方法，且响应原样透传门面口径")
    void eachRequestDelegatesToExactlyOneFacadeMethod() throws Exception {
        mockMvc.perform(get("/internal/channels"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.routingEnabled").value(true))
                .andExpect(jsonPath("$.channels[0].code").value("ALIPAY"));

        assertThat(service.snapshotCalls).isEqualTo(1);
        assertThat(service.previewCalls).isZero();
        assertThat(service.overrideCalls).isZero();
    }

    @Test
    @DisplayName("可用性开关：入参原样交给门面（合法取值清单在门面侧，接入层不认识渠道枚举）")
    void availabilityOverrideHandsRawInputToTheFacade() throws Exception {
        mockMvc.perform(post(AVAILABILITY_PATH, "ALIPAY")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DOWN\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.channelCode").value("ALIPAY"))
                .andExpect(jsonPath("$.status").value("DOWN"));

        assertThat(service.overrideCalls).isEqualTo(1);
        assertThat(service.lastChannelCode).isEqualTo("ALIPAY");
        assertThat(service.lastRawStatus)
                .as("大小写归一与合法性判定属于应用门面——接入层若自己 valueOf，"
                        + "就等于把 RoutingProperties 的枚举泄漏到 api 层（FR-009）")
                .isEqualTo("DOWN");
        assertThat(service.snapshotCalls).isZero();
        assertThat(service.previewCalls).isZero();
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

    /** 本类自己声明的 {@code @GetMapping} / {@code @PostMapping} 路径。 */
    private static List<String> mappedPaths(Class<?> type) {
        List<String> paths = new ArrayList<>();
        for (Method method : type.getDeclaredMethods()) {
            GetMapping get = method.getAnnotation(GetMapping.class);
            if (get != null) {
                paths.addAll(Arrays.asList(get.value()));
            }
            PostMapping post = method.getAnnotation(PostMapping.class);
            if (post != null) {
                paths.addAll(Arrays.asList(post.value()));
            }
        }
        return paths;
    }

    /** 记账门面替身：只统计「谁被调了几次、收到什么」，本类不测路由规则本身。 */
    private static final class RecordingAdminService implements ChannelAdminService {

        private int snapshotCalls;
        private int previewCalls;
        private int overrideCalls;
        private String lastChannelCode;
        private String lastRawStatus;

        @Override
        public ChannelRoutingSnapshot routingSnapshot() {
            snapshotCalls++;
            return new ChannelRoutingSnapshot(true,
                    List.of(new ChannelEntry("ALIPAY", "UP", 10, true)));
        }

        @Override
        public RoutePreview routePreview() {
            previewCalls++;
            return new RoutePreview(true, "ALIPAY", List.of("ALIPAY"), List.of(new ExcludedEntry("MOCK", "disabled")));
        }

        @Override
        public AvailabilityOverride overrideAvailability(String channelCode, String rawStatus) {
            overrideCalls++;
            lastChannelCode = channelCode;
            lastRawStatus = rawStatus;
            return new AvailabilityOverride(channelCode, rawStatus, "in-memory override");
        }
    }
}
