package com.payment.payment.api;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Payment 域的 Web 层配置：注册本域的安全守卫（Feature 009 / ADR-0024 / ADR-0025）。
 *
 * <ul>
 *   <li>{@link ResolveAuthorizationInterceptor}：{@code /payments/{id}/resolve} 人工收敛端点的
 *       {@code X-Admin-Token} 鉴权（F2 修复）。</li>
 *   <li>{@link InternalServiceAuthInterceptor}：{@code /internal/**} 内部端点鉴权
 *       （<b>ADR-0024 / 0034~0037 本期为空实现</b>）。</li>
 * </ul>
 *
 * <h3>spec 041 / T18：渠道回调验签过滤器已迁出本类</h3>
 * <p>改造前本类同时注册 {@code ChannelCallbackSignatureFilter}（渠道回调 {@code /callbacks/*}
 * 的验签骨架）并启用 {@code channel.infra.config.RoutingProperties}——那是
 * <b>Payment 侧配置渠道域的 HTTP 入口与配置</b>，既违反 ADR-0084 plan §2
 * （Payment 禁止依赖 Channel 的 infra / 配置），也让「渠道回调怎么准入」这件事的归属变得模糊。
 * 两者已随 spec 041 / T18 迁入渠道域，见 {@code com.payment.channel.infra.ChannelCallbackWebConfig}。</p>
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final ResolveAuthorizationInterceptor resolveInterceptor;
    private final InternalServiceAuthInterceptor internalAuthInterceptor;

    public WebConfig(ResolveAuthorizationInterceptor resolveInterceptor,
                     InternalServiceAuthInterceptor internalAuthInterceptor) {
        this.resolveInterceptor = resolveInterceptor;
        this.internalAuthInterceptor = internalAuthInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(resolveInterceptor)
                // spec 041 / T19：支付收敛端点随 ADR-0084 决策 3 迁到 /api/payments/**，
                // 守卫模式同步——漏改会让 X-Admin-Token 静默失效（人工裁定端点裸奔）。
                .addPathPatterns("/api/payments/*/resolve")
                // spec 034 / T9：台账人工重放端点与 resolve 同守卫（X-Admin-Token）
                .addPathPatterns("/internal/payments/pending-postings/**");
        // spec 041 / T12：唯一回调入口 /callbacks/channels/** 不在 /internal/** 之下，
        // 因此天然不受内部服务鉴权管辖——原先的两条 excludePathPatterns 随之删除
        // （它们排除的 /internal/payments/** 回调路径已不存在）。
        registry.addInterceptor(internalAuthInterceptor)
                .addPathPatterns("/internal/**");
    }
}
