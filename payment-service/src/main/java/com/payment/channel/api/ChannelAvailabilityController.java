package com.payment.channel.api;

import com.payment.channel.application.ChannelAdminService;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 演示期可用性覆盖开关（Feature 028 / FR-034 尾注 / Batch G；spec 041 / T13 改名）。
 *
 * <p><b>为什么它是独立文件、且带 {@code @Profile("demo")}</b>：这是本域唯一的<b>写</b>入口
 * （INV-010：状态推进必须是显式命令），而且生产环境不应存在「随手改路由输入」的入口。
 * 用 profile 而不是运行期开关，是因为「这个 Bean 在不在容器里」是启动期可判定的——
 * 一个永远返回 403 的开关仍会出现在 actuator 的端点清单里，profile 不会。</p>
 *
 * <p>覆盖只改内存中的路由配置，<b>不落库、不广播</b>，重启即回到配置值——
 * 演示状态不会泄漏成持久状态。</p>
 *
 * <h3>端点改名（spec 041 / T13 / migration-map B6）</h3>
 * <p>{@code POST /internal/channels/{code}/status} →
 * {@code POST /internal/channels/{channelCode}/availability}。
 * 取 {@code availability} 是因为它改的是<b>路由可用性输入</b>（{@code UP / DEGRADED / DOWN}），
 * 而不是渠道单状态机里的 status——两个 status 在同一路径空间里同名，排障时读错一次就会
 * 把「渠道单卡在 PENDING」误当成「渠道被置 DOWN」。路径变量同时统一为 {@code {channelCode}}。
 * 旧路径<b>不保留别名</b>（ADR-0084 决策 3）。</p>
 *
 * <h3>本类只做两件事（FR-009）</h3>
 * <p>取路径变量与请求体的 {@code status} 原样交给 {@link ChannelAdminService}。
 * 「合法取值有哪些」「渠道码是否已注册」都在门面侧判定——本类若自己
 * {@code valueOf(...)}，就等于把 {@code RoutingProperties.AvailabilityStatus}
 * 这个 infra 枚举泄漏进 api 层。</p>
 */
@RestController
@Profile("demo")
public class ChannelAvailabilityController {

    private final ChannelAdminService adminService;

    public ChannelAvailabilityController(ChannelAdminService adminService) {
        this.adminService = adminService;
    }

    @PostMapping("/internal/channels/{channelCode}/availability")
    public ChannelAdminService.AvailabilityOverride override(
            @PathVariable("channelCode") String channelCode,
            @RequestBody(required = false) Map<String, String> body) {
        String rawStatus = body == null ? null : body.get("status");
        return adminService.overrideAvailability(channelCode, rawStatus);
    }
}
