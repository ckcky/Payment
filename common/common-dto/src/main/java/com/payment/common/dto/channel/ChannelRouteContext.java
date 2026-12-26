package com.payment.common.dto.channel;

/**
 * 一次渠道选路的输入上下文（spec 028 / FR-017，ADR-0073；spec 041 / T18 迁入 common-dto）。
 *
 * <h3>为什么它必须在 common-dto（而不是 {@code channel.application}）</h3>
 * <p>选路是 Payment 侧的<b>正常调用</b>：{@code ChannelGateway#route} 的入参。
 * ADR-0084 plan §2 明确「Payment 可依赖 {@code channel.application.port.ChannelGateway}
 * 与共享 DTO；<b>禁止</b>依赖 Channel 的其他 application 类型」——原
 * {@code channel.application.RouteContext} 正是那类「其他 application 类型」，
 * 故它随 spec 041 迁入 {@code common-dto}，Payment 侧不再编译依赖渠道域内部包。</p>
 *
 * <h3>一期只有 {@code requestedChannelCode} 参与决策</h3>
 * <p>{@code amountMinor} / {@code currencyCode} <b>当前未使用</b>，为将来加「金额条件规则」
 * （如大额走某渠道）预留签名。<b>误认为已生效是常见误读</b>，故在此显式标注。</p>
 *
 * @param amountMinor          本次支付金额（最小货币单位）—— <b>当前未使用</b>，为条件规则预留
 * @param currencyCode         币种 —— <b>当前未使用</b>，同为条件规则预留
 * @param requestedChannelCode 调用方显式指定的渠道码；{@code null} / 空 = 只表达支付意图，由平台选路。
 *                             <b>非空即优先返回</b>（US3：Router 对显式意图零干预）。
 */
public record ChannelRouteContext(long amountMinor, String currencyCode, String requestedChannelCode) {

    /** 便捷构造：不指定渠道（US2 主路径）。 */
    public static ChannelRouteContext auto(long amountMinor, String currencyCode) {
        return new ChannelRouteContext(amountMinor, currencyCode, null);
    }

    /** 是否为显式指定渠道（US3）。 */
    public boolean hasRequestedCode() {
        return requestedChannelCode != null && !requestedChannelCode.isBlank();
    }
}
