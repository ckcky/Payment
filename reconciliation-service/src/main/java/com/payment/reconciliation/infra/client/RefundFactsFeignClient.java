package com.payment.reconciliation.infra.client;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/**
 * reconciliation-service → payment-service 的 Feign 适配器（已确认退款事实查询）。
 *
 * <p>Feature 015/P3：退款域并入 payment-service（ADR-0064），REFUND 事实端点随退款域迁至 8084；
 * spec 038 起退款降为 payment 域内操作切片（原 {@code com.payment.refund} 顶层包已消灭）。
 * 原服务名 refund-service 已从 Nacos 注册表退役。</p>
 *
 * <p><b>spec 041 / T22（ADR-0084 决策 3）</b>：退款事实窗口由
 * {@code /internal/payments/refunds/confirmed-facts} 正名为
 * <b>{@code /internal/refunds/confirmed-facts}</b>——退款是 payment 域内的<b>操作切片</b>，
 * 不是支付单的子资源，故前缀与支付事实（{@code /internal/payments/confirmed-facts}）平级。
 * 旧路径一次性替换，不保留转发 / 别名 / {@code @Deprecated} 兼容层。</p>
 *
 * <p>032/H-032-1：{@code period} 可选查询参数（缺省 = 全量，兼容窗口）。</p>
 */
@FeignClient(name = "payment-service", contextId = "refundFactsClient",
        configuration = FactsClientConfig.class)
public interface RefundFactsFeignClient {

    @GetMapping("/internal/refunds/confirmed-facts")
    List<RefundFactDto> fetchConfirmedFacts(@RequestParam(value = "period", required = false) String period);
}
