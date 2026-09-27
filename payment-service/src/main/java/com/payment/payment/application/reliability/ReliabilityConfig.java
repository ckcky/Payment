package com.payment.payment.application.reliability;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 支付可靠性配置（plan T002 / ADR-0003~0005）。
 *
 * <p>所有阈值均可配置覆盖；未配置时取下列默认值（spec Assumptions）。</p>
 */
@Component
@ConfigurationProperties(prefix = "payment.reliability")
public class ReliabilityConfig {

    /** 支付处于 PROCESSING 超过该时长且无明确结果即判定超时进入 UNKNOWN（ADR-0004）。默认 30s。 */
    private Duration timeout = Duration.ofSeconds(30);

    /** 超时扫描调度间隔（毫秒），由 {@code @Scheduled(fixedDelay)} 使用（ADR-0004）。默认 10000ms。 */
    private long timeoutScanIntervalMs = 10_000;

    // ⚠️ spec 041 / T16：`retry-max-attempts` 与 `retry-backoff` 两个键**已迁出本类**。
    // 重试语义随「外部调用 → 收敛」一并下沉进渠道域（可重试性只看通信响应码，而跨域回执
    // 刻意不携带响应码 ⇒ 只有渠道域判得了「要不要重放」，见 ChargeRetryPolicy 的 javadoc）。
    // 两个键的**配置名与环境变量名保持不变**，现由
    // com.payment.channel.infra.config.ChargeRetryProperties 绑定（同一前缀、键集不相交）。

    /** UNKNOWN 主动查询尝试上限，达到后停止自动查询（ADR-0003）。默认 5。 */
    private int queryMaxAttempts = 5;

    /** UNKNOWN 主动查询调度间隔（毫秒），由 {@code @Scheduled(fixedDelay)} 使用（ADR-0003）。默认 15000ms。 */
    private long queryIntervalMs = 15_000;

    public Duration getTimeout() {
        return timeout;
    }

    public void setTimeout(Duration timeout) {
        this.timeout = timeout;
    }

    public long getTimeoutScanIntervalMs() {
        return timeoutScanIntervalMs;
    }

    public void setTimeoutScanIntervalMs(long timeoutScanIntervalMs) {
        this.timeoutScanIntervalMs = timeoutScanIntervalMs;
    }

    public int getQueryMaxAttempts() {
        return queryMaxAttempts;
    }

    public void setQueryMaxAttempts(int queryMaxAttempts) {
        this.queryMaxAttempts = queryMaxAttempts;
    }

    public long getQueryIntervalMs() {
        return queryIntervalMs;
    }

    public void setQueryIntervalMs(long queryIntervalMs) {
        this.queryIntervalMs = queryIntervalMs;
    }
}
