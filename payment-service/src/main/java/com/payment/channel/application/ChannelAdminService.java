package com.payment.channel.application;

import java.util.List;

/**
 * 渠道路由与可用性管理门面（spec 041 / T13 / FR-009、FR-011）。
 *
 * <h3>为什么要有这个门面</h3>
 * <p>改造前 {@code channel/api/ChannelAdminController} 直接持有三件<b>渠道基础设施</b>：
 * {@code RoutingProperties}（{@code infra.config}）与 {@code ConfiguredChannelRouter}（{@code infra}）。
 * 于是「渠道有哪些码 / 优先级多少 / 此刻会选谁」这些答案，是由 HTTP 接入层自己去读配置对象拼出来的——
 * 路由规则的解读权因此分散在 {@code api} 与 {@code infra} 两处，任何一侧改了口径都不会被发现。</p>
 *
 * <p>FR-009 要求 Controller 只做「入参校验 + 调用<b>单一</b>本域应用入口 + 响应转换」。
 * 本门面就是那个入口：<b>路由配置的解读只有一处</b>，接入层退化成纯转发。</p>
 *
 * <h3>实现放在 infra（与 {@code ChannelOrderService} 同构）</h3>
 * <p>接口在 {@code application}，实现在 {@code infra}（持配置与路由器）——依赖方向
 * {@code infra → application}，不违反 ADR-0084 的四层单向约束。</p>
 *
 * <h3>返回类型为什么是本层 record</h3>
 * <p>三个方法的返回结构都是「路由配置的纯数据投影」，不含任何 infra 类型
 * （{@code RoutingProperties.AvailabilityStatus} 已在这里被压成 {@code String} 口径）。
 * 若再在 {@code api} 里复制一层形状完全相同的 DTO，只是把同样的字段抄第二遍，
 * 换不来任何封装——这与 {@code ChannelCallbackHandler} 直接向 HTTP 返回
 * {@code ChannelCallbackAck} 是同一种取舍。</p>
 *
 * <h3>只读 vs 演示命令（INV-010）</h3>
 * <p>{@link #routingSnapshot()} 与 {@link #routePreview()} 是<b>查询</b>，零副作用
 * （FR-045 明确要求 dry-run 不落库）；{@link #overrideAvailability(String, String)}
 * 是<b>显式命令</b>，只在 {@code demo} profile 下经 HTTP 可达。</p>
 */
public interface ChannelAdminService {

    /** FR-044：各渠道身份、可用性、优先级与是否参与自动选路。只读。 */
    ChannelRoutingSnapshot routingSnapshot();

    /** FR-045：dry-run 路由预览（此刻不指定渠道会选谁 + 候选排序 + 排除理由）。零副作用。 */
    RoutePreview routePreview();

    /**
     * 演示期可用性覆盖（FR-034 尾注 / Batch G）：把某渠道置为 {@code UP / DEGRADED / DOWN}。
     *
     * <p>不落库、不广播——覆盖只存活于当前 JVM，重启回到配置值，避免演示状态泄漏成持久状态。</p>
     *
     * @param channelCode 渠道码（大小写不敏感；未注册则拒绝）
     * @param rawStatus   原始状态串（大小写不敏感；非法值则拒绝并列出合法取值）
     * @throws com.payment.common.core.error.BizException {@code INVALID_ARGUMENT}
     *         —— 状态值非法，或渠道码未注册
     */
    AvailabilityOverride overrideAvailability(String channelCode, String rawStatus);

    /** FR-044 响应：全局开关 + 各渠道条目。 */
    record ChannelRoutingSnapshot(boolean routingEnabled, List<ChannelEntry> channels) {
    }

    /** 单个渠道条目（{@code status} 已压成枚举名口径）。 */
    record ChannelEntry(String code, String status, Integer priority, boolean enabled) {
    }

    /** FR-045 响应。 */
    record RoutePreview(boolean routingEnabled, String wouldRouteTo,
                        List<String> orderedCandidates, List<ExcludedEntry> excluded) {
    }

    /** 被排除的候选与理由。 */
    record ExcludedEntry(String code, String reason) {
    }

    /** 演示期覆盖结果（{@code note} 说明覆盖的生命周期，避免被误读成持久配置）。 */
    record AvailabilityOverride(String channelCode, String status, String note) {
    }
}
