package com.payment.channel.application;

import java.time.Duration;

/**
 * 渠道扣款的内联重试策略（spec 041 / T16；ADR-0012~0014 修订版）。
 *
 * <h3>为什么重试判定必须留在渠道域（而不是由调用方按回执决定）</h3>
 * <p>可重试性只看<b>通信响应码</b>（{@code TransportCode != SUCCESS} 即重试，超时算通信失败），
 * 而跨域回执 {@code ChannelPayReceipt} 按 spec 037 的设计<b>刻意不携带</b>任何传输/业务响应码
 * ——它只给三档结论（{@code SUCCESS / FAILURE / UNKNOWN}）。</p>
 *
 * <p>而 {@code UNKNOWN} 恰好<b>同时</b>覆盖两种语义完全相反的形态：
 * 「通信失败（该重试）」与「通信成功但业务无结论（不该重试，应转主动查询）」。
 * 因此调用方<b>无法</b>从回执里推出「要不要重放」；把重试环留在调用方只会让这条判断失真。</p>
 *
 * <p>本端口把「重试几次、退避多久」这两个可配置项交给渠道域，重试环因此能与
 * 「外部调用 → 收敛」固定在同一个模板方法内（FR-004 / FR-008），
 * 且收敛只发生<b>一次</b>（携带真实的 {@code retries}），符合 ADR-0013
 * 「重试不落库，最终一次性写入」。</p>
 *
 * <p>实现落在 infra（读配置）；{@code application} 只依赖本接口。</p>
 */
public interface ChargeRetryPolicy {

    /** 渠道调用上限（<b>含首次</b>）。返回 {@code <= 1} 表示不重试。 */
    int maxAttempts();

    /**
     * 第 {@code retryIndex} 次重试（0 起）的退避时长；越界取序列最后一项。
     * 实现 MUST 对空配置给出确定性的兜底值，不得返回 {@code null}。
     */
    Duration backoffFor(int retryIndex);

    /** 不重试的策略（兼容路径与显式「只调一次」场景）。 */
    static ChargeRetryPolicy none() {
        return new ChargeRetryPolicy() {
            @Override
            public int maxAttempts() {
                return 1;
            }

            @Override
            public Duration backoffFor(int retryIndex) {
                return Duration.ZERO;
            }
        };
    }
}
