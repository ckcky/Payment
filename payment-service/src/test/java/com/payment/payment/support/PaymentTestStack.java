package com.payment.payment.support;

import com.payment.common.dto.rpc.PaymentSucceededRequest;
import com.payment.common.core.observability.NoopBusinessMetrics;
import com.payment.common.core.observability.StructuredAuditLogger;
import com.payment.payment.application.CreatePaymentCommand;
import com.payment.payment.application.LedgerPostingGateway;
import com.payment.payment.application.OrderGateway;
import com.payment.payment.application.PaymentApplicationService;
import com.payment.payment.application.PaymentPersistence;
import com.payment.payment.application.PaymentCallbackService;
import com.payment.payment.application.PaymentResultProcessor;
import com.payment.payment.application.PaymentUnknownResolutionService;
import com.payment.channel.application.ChargeRetryPolicy;
import com.payment.channel.application.DefaultChannelGateway;
import com.payment.channel.application.PaymentChannel;
import com.payment.channel.application.SingleChannelRegistry;
import com.payment.channel.application.port.ChannelGateway;
import com.payment.channel.infra.config.ChargeRetryProperties;
import com.payment.channel.infra.persistence.InMemoryChannelOrderRepository;
import com.payment.payment.infra.InMemoryPaymentRepository;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 支付服务测试栈：内存仓储 + 记录式履约 RPC fake + 真实应用服务编排。
 */
public final class PaymentTestStack {

    public final InMemoryPaymentRepository payments = new InMemoryPaymentRepository();
    public final InMemoryChannelOrderRepository attempts = new InMemoryChannelOrderRepository();
    public final RecordingOrderGateway order = new RecordingOrderGateway();

    /**
     * 渠道网关门面（spec 041 / T17）：回调 / 人工收敛路径经它收敛渠道单并取回渠道码。
     *
     * <p>无注册表、无 Router（本栈不测渠道解析）——{@code convergeChannelOrder} 只用渠道单服务，
     * 故 {@code registry} 传 {@code null} 即可；渠道单服务就是 {@link #attempts}
     * （{@code InMemoryChannelOrderRepository} 同时实现 {@code ChannelOrderService}）。</p>
     */
    public final ChannelGateway gateway =
            new DefaultChannelGateway(null, null, null, attempts, fastRetryPolicy());

    public final PaymentResultProcessor processor =
            new PaymentResultProcessor(payments, gateway, order);
    public final PaymentUnknownResolutionService resolution =
            new PaymentUnknownResolutionService(payments, processor, new NoopBusinessMetrics(),
                    new StructuredAuditLogger());
    public final PaymentCallbackService callback =
            new PaymentCallbackService(processor, payments, new NoopBusinessMetrics(),
                    new StructuredAuditLogger());

    /**
     * 退避压到 1ms 的渠道扣款重试策略（spec 041 / T16）。
     *
     * <p>重试环已随「外部调用 → 收敛」下沉进渠道网关的模板方法（{@code DefaultChannelGateway#pay}），
     * 在<b>本次请求线程内</b>同步退避、<b>不落库</b>（ADR-0013）；退避压到 1ms 只是为了让测试
     * 不真实等待。</p>
     */
    public static ChargeRetryPolicy fastRetryPolicy() {
        ChargeRetryProperties policy = new ChargeRetryProperties();
        policy.setRetryBackoff(List.of(Duration.ofMillis(1), Duration.ofMillis(1), Duration.ofMillis(1)));
        return policy;
    }

    /**
     * 在给定渠道单仓储上装配「无注册表、无 Router」的门面（spec 041 / T18）。
     *
     * <p>反向路径（事实回带 / 退款渠道单收敛 / 超时扫描）只需要渠道单服务；
     * 无注册表时 {@code requireRegistered} / {@code query} 会抛
     * {@link IllegalStateException}——那些用例需要显式给注册表。</p>
     */
    public static ChannelGateway gatewayOver(InMemoryChannelOrderRepository orders) {
        return new DefaultChannelGateway(null, null, null, orders, null);
    }

    /**
     * 在给定渠道 + 渠道单仓储上装配「单通道注册表」门面（spec 041 / T18）。
     *
     * <p>既有单测的注入形态：一个渠道桩 + 一个内存渠道单仓储。等价于改造前
     * 「单通道注册表 + 渠道单仓储」两个夹具参数。</p>
     */
    public static ChannelGateway gatewayOver(PaymentChannel channel,
                                            InMemoryChannelOrderRepository orders) {
        return new DefaultChannelGateway(
                new SingleChannelRegistry(channel), null, null, orders, fastRetryPolicy());
    }

    public PaymentApplicationService appService(PaymentChannel channel) {
        return appService(channel, null);
    }

    /**
     * 带账本网关的构造（spec 030 / B1 T10）：{@code ledgerGateway} 为 {@code null} 时回落
     * 「不接账本」的兼容构造（既有测试零改动）；非空时走账本兼容构造，使**同步成功路径**
     * 的记账调用可被记录，从而与**回调收敛路径**断言出同一个 postingKey（FR-221）。
     *
     * <p><b>spec 041 / T16</b>：渠道网关按「单通道注册表 + 渠道单服务 + 快速重试策略」显式装配。
     * 渠道单的开立与收敛（含重试轮次落库）由网关模板方法负责，payment 侧只说 common-dto 契约
     * ——原先注入的 {@code PaymentRetryService} 已随重试下沉而删除。</p>
     */
    public PaymentApplicationService appService(PaymentChannel channel, LedgerPostingGateway ledgerGateway) {
        PaymentPersistence persistence = new PaymentPersistence(payments);
        // InMemoryChannelOrderRepository 同时实现 ChannelOrderRepository 与 ChannelOrderService，
        // 故可直接充当网关的渠道单服务（测试栈里两件是同一实例，与生产装配口径一致）。
        ChannelGateway gateway = new DefaultChannelGateway(
                new SingleChannelRegistry(channel), null, null, attempts, fastRetryPolicy());
        // Feature 016（ADR-0054）：payment 不再持有履约网关；order 回写直接走记录式 fake
        if (ledgerGateway == null) {
            return new PaymentApplicationService(payments, persistence, order,
                    new NoopBusinessMetrics(), new StructuredAuditLogger(), gateway);
        }
        return new PaymentApplicationService(payments, persistence, order, ledgerGateway,
                new NoopBusinessMetrics(), new StructuredAuditLogger(), gateway, null);
    }

    public CreatePaymentCommand command(String idempotencyKey) {
        return new CreatePaymentCommand("txn-1", "order-1", "user-1", 100, "CNY", idempotencyKey, "mock", "M001");
    }

    /** 记录订单回写 RPC 调用，供测试断言（Feature 016：payment 业务侧仅通知 order）。 */
    public static final class RecordingOrderGateway implements OrderGateway {

        public final List<PaymentSucceededRequest> succeededRequests = new ArrayList<>();
        public final List<com.payment.common.dto.rpc.RefundResultNotification> refundNotifications =
                new ArrayList<>();

        @Override
        public void notifyPaymentSucceeded(PaymentSucceededRequest request) {
            succeededRequests.add(request);
        }

        @Override
        public void notifyRefundResult(com.payment.common.dto.rpc.RefundResultNotification notification) {
            refundNotifications.add(notification);
        }
    }
}
