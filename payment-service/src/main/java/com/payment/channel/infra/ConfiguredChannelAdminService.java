package com.payment.channel.infra;

import com.payment.channel.application.ChannelAdminService;
import com.payment.channel.application.ChannelRegistry;
import com.payment.channel.infra.config.RoutingProperties;
import com.payment.common.core.error.BizException;
import com.payment.common.core.error.ErrorCodes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 渠道路由与可用性管理门面的实现（spec 041 / T13）。
 *
 * <p><b>为什么实现在 infra 而不是 api</b>：本类要读 {@link RoutingProperties}（{@code infra.config}）
 * 与 {@link ConfiguredChannelRouter}（{@code infra}），二者都是渠道基础设施。放在 infra，
 * 依赖方向就是 {@code infra → application}（实现依赖抽象），与
 * {@code infra.persistence.ChannelOrderServiceImpl} 同构；放在 api 则会让接入层重新握住配置对象，
 * 那正是 T13 要消除的形态。</p>
 *
 * <h3>改造前后的差异（只有一处，但是关键的一处）</h3>
 * <p>改造前「路由配置怎么解读」分散在两处：{@code ConfiguredChannelRouter}（选路时）与
 * {@code ChannelAdminController}（对外列出时）。二者各自调 {@code statusOf / priorityOf /
 * isChannelEnabled} 拼自己的视图，改口径要记得改两个地方。现在这两个视图都由本类产出——
 * <b>解释权回到一处</b>。</p>
 *
 * <h3>零副作用 vs 显式命令（INV-010）</h3>
 * <p>{@link #routingSnapshot()} / {@link #routePreview()} 只读；{@link #overrideAvailability}
 * 只改内存中的 {@link RoutingProperties}，不落库、不广播，重启即回到配置值。</p>
 */
@Component
public class ConfiguredChannelAdminService implements ChannelAdminService {

    private static final String DEMO_OVERRIDE_NOTE =
            "in-memory override for the demo profile only; reset on restart";

    private final ChannelRegistry registry;
    private final RoutingProperties properties;
    private final ConfiguredChannelRouter router;

    public ConfiguredChannelAdminService(ChannelRegistry registry,
                                         RoutingProperties properties,
                                         ConfiguredChannelRouter router) {
        this.registry = registry;
        this.properties = properties;
        this.router = router;
    }

    /** FR-044：按注册表列举渠道，逐条附上配置态（可用性 / 优先级 / 是否参与自动选路）。 */
    @Override
    public ChannelRoutingSnapshot routingSnapshot() {
        List<ChannelEntry> entries = new ArrayList<>();
        for (String code : registry.registeredCodes()) {
            entries.add(new ChannelEntry(
                    code,
                    properties.statusOf(code).name(),
                    properties.priorityOf(code),
                    properties.isChannelEnabled(code)));
        }
        return new ChannelRoutingSnapshot(properties.isEnabled(), entries);
    }

    /** FR-045：把路由器的 dry-run 快照转成对外口径（不产生任何副作用）。 */
    @Override
    public RoutePreview routePreview() {
        ConfiguredChannelRouter.RoutePreview preview = router.preview();
        List<ExcludedEntry> excluded = preview.excluded().stream()
                .map(e -> new ExcludedEntry(e.code(), e.reason()))
                .toList();
        return new RoutePreview(properties.isEnabled(), preview.wouldRouteTo(),
                preview.orderedCandidates(), excluded);
    }

    /**
     * 演示期可用性覆盖（FR-034 尾注）。
     *
     * <p><b>校验顺序保持不变</b>（先状态值、后渠道码）：错误信息与报错优先级是既有 demo 脚本与
     * 排障习惯依赖的口径，重构不该顺手改掉。</p>
     */
    @Override
    public AvailabilityOverride overrideAvailability(String channelCode, String rawStatus) {
        RoutingProperties.AvailabilityStatus status = parseStatus(rawStatus);
        String code = normalizeAndRequireRegistered(channelCode);

        Map<String, RoutingProperties.Availability> availability = properties.getAvailability();
        if (availability == null || availability.isEmpty()) {
            availability = new LinkedHashMap<>();
            properties.setAvailability(availability);
        }
        RoutingProperties.Availability entry = new RoutingProperties.Availability();
        entry.setStatus(status);
        availability.put(code, entry);

        return new AvailabilityOverride(code, status.name(), DEMO_OVERRIDE_NOTE);
    }

    /** 合法取值清单由本域给出——接入层不认识渠道枚举（FR-009）。 */
    private static RoutingProperties.AvailabilityStatus parseStatus(String rawStatus) {
        String normalized = rawStatus == null ? "" : rawStatus.trim().toUpperCase();
        try {
            return RoutingProperties.AvailabilityStatus.valueOf(normalized);
        } catch (IllegalArgumentException ex) {
            throw BizException.of(ErrorCodes.INVALID_ARGUMENT,
                    "unknown availability status '" + rawStatus + "'; legal values: "
                            + Arrays.toString(RoutingProperties.AvailabilityStatus.values()));
        }
    }

    /** 归一化并断言已注册（FR-029：错误信息列出已注册清单，不静默回落）。 */
    private String normalizeAndRequireRegistered(String channelCode) {
        String code = channelCode == null ? "" : channelCode.trim().toUpperCase();
        if (!registry.registeredCodes().contains(code)) {
            throw BizException.of(ErrorCodes.INVALID_ARGUMENT,
                    "unknown channelCode '" + channelCode + "'; registered channels: "
                            + registry.registeredCodes());
        }
        return code;
    }
}
