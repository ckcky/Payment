package com.payment.channel.api;

import com.payment.channel.application.ChannelAdminService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 渠道路由只读管理端点（Feature 028 / FR-044、FR-045；spec 041 / T13 收口依赖面）。
 *
 * <p>两个端点都<b>只读</b>，不改任何状态（FR-045 明确要求 dry-run 不落库）：</p>
 * <ul>
 *   <li>{@code GET /internal/channels} —— 各渠道 {@code code / status / priority / enabled}，
 *       演示页与排障两用（FR-044）；</li>
 *   <li>{@code GET /internal/channels/route-preview} —— 「此刻不指定渠道会选谁 + 候选排序 +
 *       排除理由」（FR-045）。</li>
 * </ul>
 *
 * <h3>本类只做三件事（FR-009）</h3>
 * <ol>
 *   <li>接收请求；</li>
 *   <li>调用<b>一个</b> {@link ChannelAdminService} 方法；</li>
 *   <li>把返回结构转成响应。</li>
 * </ol>
 *
 * <p><b>T13 的收口</b>：改造前本类直接注入 {@code RoutingProperties}（{@code infra.config}）与
 * {@code ConfiguredChannelRouter}（{@code infra}），自己遍历注册表拼视图——于是「路由配置怎么解读」
 * 同时存在于接入层与基础设施层两处。现在解读权收在 {@link ChannelAdminService} 的实现里，
 * 本类<b>不认识任何 infra 类型</b>，也不再是 {@code channel/api} 里唯一越过四层的地方。</p>
 *
 * <p>响应结构直接复用应用门面的 record：它是路由配置的纯数据投影，不含 infra 类型；
 * 在 api 里再抄一层形状相同的 DTO 换不来封装，与
 * {@code ChannelPluginCallbackController} 直接返回 {@code ChannelCallbackAck} 是同一种取舍。</p>
 *
 * <p><b>写入口不在这里</b>：演示期可用性覆盖是<b>显式命令</b>（INV-010），
 * 单独落在 {@link ChannelAvailabilityController}，且仅在 {@code demo} profile 注册。</p>
 */
@RestController
public class ChannelAdminController {

    private final ChannelAdminService adminService;

    public ChannelAdminController(ChannelAdminService adminService) {
        this.adminService = adminService;
    }

    /** FR-044：各渠道身份、可用性、优先级与是否参与自动选路。 */
    @GetMapping("/internal/channels")
    public ChannelAdminService.ChannelRoutingSnapshot list() {
        return adminService.routingSnapshot();
    }

    /** FR-045：dry-run 路由预览，无任何落库。 */
    @GetMapping("/internal/channels/route-preview")
    public ChannelAdminService.RoutePreview routePreview() {
        return adminService.routePreview();
    }
}
