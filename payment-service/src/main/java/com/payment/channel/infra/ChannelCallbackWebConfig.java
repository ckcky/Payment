package com.payment.channel.infra;

import com.payment.channel.infra.config.RoutingProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * 渠道域的 Web 层配置（spec 041 / T18：从 {@code payment.api.WebConfig} 迁入）。
 *
 * <h3>为什么它属于渠道域</h3>
 * <p>它装配的两件东西都是<b>渠道域自己的</b>：</p>
 * <ul>
 *   <li>{@link ChannelCallbackSignatureFilter}：渠道回调 {@code /callbacks/*} 的验签骨架
 *       ——回调入口是渠道域对外的 HTTP 面（FR-005 / FR-012），它的准入判定自然归渠道域；</li>
 *   <li>{@link RoutingProperties}：渠道路由与可用性配置（Feature 028 / ADR-0073），
 *       由 {@code ConfiguredChannelRouter} 消费。</li>
 * </ul>
 * <p>改造前两者挂在 {@code payment.web.WebConfig} 上，等于让 Payment 侧配置渠道域的入口
 * 与配置——违反 ADR-0084 plan §2「Payment 禁止依赖 Channel 的 infra / 配置」，
 * 也让「渠道回调怎么准入」的归属变得模糊。归位后 Payment 侧只剩自己的两个拦截器。</p>
 *
 * <h3>为什么过滤器以 {@code FilterRegistrationBean} 显式注册</h3>
 * <p>不用 {@code @Component} 自动注册：Spring Boot 的 MockMvc <b>只收集</b>
 * {@code FilterRegistrationBean}。若只注册为普通 {@code Filter} bean，集成测试会绕过过滤器，
 * 出现「测试全绿、生产行为不一致」的假绿（spec 041 / T12 的既有纪律，原样保留）。</p>
 */
@Configuration
@EnableConfigurationProperties({RoutingProperties.class})
public class ChannelCallbackWebConfig {

    /**
     * 唯一回调入口的 Servlet 前缀匹配模式（spec 041 / T12；具体路径由过滤器内部再判定）。
     *
     * <p>T12 之前这里是两条前缀（{@code /internal/payments/*} 与
     * {@code /internal/payments/refunds/*}）；两个端点删除后合并为一条。</p>
     */
    static final String CHANNEL_CALLBACK_PREFIX = "/callbacks/*";

    /**
     * 渠道回调验签过滤器（ADR-0025 占位空实现，恒放行，见 {@link ChannelCallbackSignatureFilter}）。
     * 顺序取最高优先级，确保在任何业务过滤器之前完成准入判定（本期放行，骨架保留）。
     */
    @Bean
    public FilterRegistrationBean<ChannelCallbackSignatureFilter> channelCallbackSignatureFilter() {
        FilterRegistrationBean<ChannelCallbackSignatureFilter> registration =
                new FilterRegistrationBean<>(new ChannelCallbackSignatureFilter());
        registration.addUrlPatterns(CHANNEL_CALLBACK_PREFIX);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }
}
