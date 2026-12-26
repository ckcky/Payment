package com.payment.payment.api;

import com.payment.payment.application.reliability.UnknownQueueQueryService;
import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * UNKNOWN 人工队列视图（spec 034 §7.2 / T14；spec 041 / T19 去 Repository）。
 *
 * <h3>职责边界（FR-009 / SC-009）</h3>
 * <p>改造前本类直接持有 {@code PaymentRepository} 并就地做年龄分桶——那是<b>业务口径</b>，
 * 不是 HTTP 关注点。口径已抽到 {@link UnknownQueueQueryService}（应用层），本类只剩
 * 「收参数 → 调一个方法 → 出 JSON」。视图模型（{@code UnknownQueueView} /
 * {@code UnknownQueueItem}）随之落在应用层，JSON 形状零变化。</p>
 *
 * <h3>开关（spec 040 FR-013 / NG3；spec 041 / T19 B7）</h3>
 * <p>本端点是 runbook 与 5 条 Prometheus 告警规则的排障入口，<b>默认必须开启</b>：
 * {@code matchIfMissing = true}。开关只提供「生产可关闭」能力，不改变默认行为
 * ——把默认写成关闭会让既有告警在无人察觉的情况下失去排障入口。</p>
 *
 * <p>守卫：{@code /internal/**} 由 {@code InternalServiceAuthInterceptor} 统一鉴权。
 * 只读（INV-010：GET 零副作用）。</p>
 */
@RestController
@ConditionalOnProperty(name = "payment.ops.unknown-queue.enabled", matchIfMissing = true)
public class UnknownQueueController {

    private final UnknownQueueQueryService queryService;

    public UnknownQueueController(UnknownQueueQueryService queryService) {
        this.queryService = queryService;
    }

    @GetMapping("/internal/payments/unknown")
    public UnknownQueueQueryService.UnknownQueueView unknownQueue(
            @RequestParam(name = "olderThan", required = false) Duration olderThan) {
        return queryService.view(olderThan);
    }
}
