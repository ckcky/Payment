package com.payment.channel.infra.config;

import com.payment.channel.application.ChargeRetryPolicy;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 渠道扣款重试配置（spec 041 / T16）：{@link ChargeRetryPolicy} 的生产实现。
 *
 * <h3>为什么绑 {@code payment.reliability} 前缀</h3>
 * <p>重试语义在 spec 041 / T16 随「外部调用 → 收敛」一并<b>下沉进渠道域</b>
 * （见 {@link ChargeRetryPolicy} 的 javadoc：可重试性只有渠道域判得了）。
 * 但这两个键的<b>配置名与环境变量名（{@code PAYMENT_RELIABILITY_RETRY_*}）必须保持不变</b>
 * ——改名会静默改掉运行期行为，也会让既有的部署脚本与文档失真。
 * 因此本类沿用同一前缀，只接管 {@code retry-max-attempts} / {@code retry-backoff} 两个键；
 * 其余同前缀的键（{@code timeout} / {@code query-*} 等）仍由资金动作域的
 * {@code ReliabilityConfig} 绑定，两者键集不相交。</p>
 */
@Component
@ConfigurationProperties(prefix = "payment.reliability")
public class ChargeRetryProperties implements ChargeRetryPolicy {

    /** 渠道调用上限（含首次），默认 3（ADR-0005）。 */
    private int retryMaxAttempts = 3;

    /** 重试退避序列，默认 1s / 2s / 4s（ADR-0005）。 */
    private List<Duration> retryBackoff = List.of(
            Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4));

    @Override
    public int maxAttempts() {
        return retryMaxAttempts;
    }

    @Override
    public Duration backoffFor(int retryIndex) {
        if (retryBackoff == null || retryBackoff.isEmpty()) {
            return Duration.ofSeconds(1);
        }
        return retryBackoff.get(Math.min(Math.max(retryIndex, 0), retryBackoff.size() - 1));
    }

    public int getRetryMaxAttempts() {
        return retryMaxAttempts;
    }

    public void setRetryMaxAttempts(int retryMaxAttempts) {
        this.retryMaxAttempts = retryMaxAttempts;
    }

    public List<Duration> getRetryBackoff() {
        return retryBackoff;
    }

    public void setRetryBackoff(List<Duration> retryBackoff) {
        this.retryBackoff = retryBackoff;
    }
}
