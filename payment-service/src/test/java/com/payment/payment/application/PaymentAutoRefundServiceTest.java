package com.payment.payment.application;

import com.payment.payment.application.port.PaymentResultPort;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.payment.common.core.error.BizException;
import com.payment.common.core.error.ErrorCodes;
import com.payment.common.core.observability.BusinessMetrics;
import com.payment.common.core.observability.NoopBusinessMetrics;
import com.payment.common.core.observability.StructuredAuditLogger;
import com.payment.channel.application.port.ChannelGateway;
import com.payment.common.dto.rpc.RefundCommandRequest;
import com.payment.common.dto.rpc.RefundCommandResponse;
import com.payment.payment.domain.Payment;
import com.payment.channel.domain.ChannelOrder;
import com.payment.channel.domain.ChannelOrderStatus;
import com.payment.payment.domain.PaymentStatus;
import com.payment.channel.infra.persistence.InMemoryChannelOrderRepository;
import com.payment.payment.infra.InMemoryPaymentRepository;
import com.payment.channel.infra.plugins.mock.MockChannelAdapter;
import com.payment.payment.application.refund.RefundApplicationService;
import com.payment.payment.application.refund.RefundResultProcessor;
import com.payment.payment.domain.Refund;
import com.payment.payment.domain.RefundStatus;
import com.payment.payment.infra.client.LocalPaymentRefundGateway;
import com.payment.payment.infra.InMemoryRefundRepository;
import com.payment.payment.support.PaymentTestStack;
import com.payment.payment.support.RefundTestStack;
import org.junit.jupiter.api.Test;

/**
 * 自动退款执行器测试（Feature 016 / ADR-0054 / spec 019 T107/T110）：
 * order transaction 层以 TXRF 下发命令 → payment 生成 PMRF 执行单走退款域完整生命周期。
 * 幂等键 = transactionRefundNo（TXRF）：重复触发幂等吸收、可重入回放。
 * 异步受理模式：命令响应 PROCESSING，终态经渠道回调 + RefundResultNotification 通知 order 收口。
 */
class PaymentAutoRefundServiceTest {

    private final InMemoryPaymentRepository payments = new InMemoryPaymentRepository();
    private final InMemoryChannelOrderRepository paymentAttempts = new InMemoryChannelOrderRepository();
    private final InMemoryRefundRepository refunds = new InMemoryRefundRepository();
    private final RefundTestStack refundFakes = new RefundTestStack();
    private final BusinessMetrics metrics = new NoopBusinessMetrics();

    private Payment succeededPayment() {
        Payment payment = new Payment("TXN-AR", "order-ar", "user-ar", 100, "CNY", "idem-ar");
        payments.save(payment);
        payment.start("CH-AR-1");
        payment.succeed();
        payments.save(payment);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        // Feature 028 / FR-005 / INV-6：退款渠道取自被退支付单的**生效支付渠道**记录，先落这条 PAYMENT 尝试。
        paymentAttempts.save(ChannelOrder.rehydrate(null, payment.getPaymentNo(), "MOCK", 0,
                java.time.Instant.now(), java.time.Instant.now(), "mock-ref", ChannelOrderStatus.SUCCEEDED,
                null, null, 0, ChannelOrder.TYPE_PAYMENT, 100, "CNY"));
        return payment;
    }

    private PaymentAutoRefundService service(MockChannelAdapter channel) {
        // spec 041 / T18：退款渠道解析 + 退款渠道单收敛统一经渠道网关门面
        // （改造前是「渠道 + 渠道单仓储」两个直连参数）
        ChannelGateway channelGateway = PaymentTestStack.gatewayOver(channel, paymentAttempts);
        PaymentRefundService paymentRefundService = new PaymentRefundService(
                payments, channelGateway, metrics, new StructuredAuditLogger());
        RefundResultProcessor processor = new RefundResultProcessor(
                refunds, refundFakes.order, refundFakes.ledger,
                channelGateway, refundFakes.payment,
                new NoopBusinessMetrics(), new StructuredAuditLogger(),
                com.payment.payment.application.mq.MqTestSupport.off());
        RefundApplicationService refundApplicationService = new RefundApplicationService(
                refunds, new LocalPaymentRefundGateway(paymentRefundService), processor,
                new NoopBusinessMetrics(), new StructuredAuditLogger());
        return new PaymentAutoRefundService(payments, refundApplicationService, metrics);
    }

    private RefundCommandRequest command(String paymentNo) {
        return new RefundCommandRequest("TXRF-AR-1", "TXN-AR", paymentNo, "order-ar", "user-ar", 100, "CNY");
    }

    @Test
    void refundCommandCreatesPmrfRefundAndSucceedsThroughChannel() {
        Payment payment = succeededPayment();
        PaymentAutoRefundService service = service(new MockChannelAdapter(MockChannelAdapter.Scenario.SUCCESS));

        RefundCommandResponse response = service.refundByOrder(command(payment.getPaymentNo()));

        assertThat(response.status()).isEqualTo("SUCCEEDED");
        // 双层单号：支付层执行单自生成 PMRF，幂等键 = TXRF（spec 019 / T107）
        assertThat(response.refundNo()).startsWith("PMRF");
        assertThat(refunds.findByPaymentNo(payment.getPaymentNo())).hasSize(1);
        Refund refund = refunds.findByPaymentNo(payment.getPaymentNo()).get(0);
        assertThat(refund.getIdempotencyKey()).isEqualTo("TXRF-AR-1");
        assertThat(refund.getTransactionRefundNo()).isEqualTo("TXRF-AR-1");
        assertThat(refund.getTransactionNo()).isEqualTo("TXN-AR");
        // Feature 028：PAYMENT 尝试（生效支付渠道）之外新增 1 条 REFUND 尝试，共 2 条
        assertThat(paymentAttempts.findByPaymentNo(payment.getPaymentNo())).hasSize(2);
        assertThat(paymentAttempts.findByPaymentNo(payment.getPaymentNo()).stream()
                .filter(a -> ChannelOrder.TYPE_REFUND.equals(a.getAttemptType())).count())
                .isEqualTo(1);
        // 支付单保留 SUCCEEDED，不回滚
        assertThat(payments.findByPaymentNo(payment.getPaymentNo()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.SUCCEEDED);
        // 记账幂等键 = PMRF（"REFUND:" 前缀由出站网关添加，T109 修双重前缀）
        assertThat(refundFakes.ledger.postingKeys).hasSize(1);
        assertThat(refundFakes.ledger.postingKeys.get(0)).startsWith("PMRF");
        // 终态通知 order（TXRF+PMRF 双号，ADR-0067）
        assertThat(refundFakes.order.refundNotifications).hasSize(1);
        assertThat(refundFakes.order.refundNotifications.get(0).transactionRefundNo()).isEqualTo("TXRF-AR-1");
    }

    @Test
    void duplicateCommandReplaysSameExecutionRefund() {
        Payment payment = succeededPayment();
        PaymentAutoRefundService service = service(new MockChannelAdapter(MockChannelAdapter.Scenario.SUCCESS));

        RefundCommandResponse first = service.refundByOrder(command(payment.getPaymentNo()));
        RefundCommandResponse second = service.refundByOrder(command(payment.getPaymentNo()));

        assertThat(second.refundNo()).isEqualTo(first.refundNo());
        assertThat(refunds.findByPaymentNo(payment.getPaymentNo())).hasSize(1);
    }

    @Test
    void skipsNonSucceededPayment() {
        Payment payment = new Payment("TXN-AR2", "order-ar2", "user-ar", 100, "CNY", "idem-ar2");
        payments.save(payment); // PENDING，未支付成功
        PaymentAutoRefundService service = service(new MockChannelAdapter(MockChannelAdapter.Scenario.SUCCESS));

        assertThatThrownBy(() -> service.refundByOrder(command(payment.getPaymentNo())))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(ErrorCodes.STATE_TRANSITION_VIOLATION);
        assertThat(refunds.findByPaymentNo(payment.getPaymentNo())).isEmpty();
    }

    @Test
    void channelBusinessFailureYieldsFailedRefundWithoutRollback() {
        Payment payment = succeededPayment();
        PaymentAutoRefundService service = service(new MockChannelAdapter(MockChannelAdapter.Scenario.FAILURE));

        RefundCommandResponse response = service.refundByOrder(command(payment.getPaymentNo()));

        assertThat(response.status()).isEqualTo("FAILED");
        assertThat(payments.findByPaymentNo(payment.getPaymentNo()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.SUCCEEDED); // 支付单事实不变，失败转人工/对账兜底
        // 失败终态也通知 order（order 侧推进退款单终态，不作资金累加）
        assertThat(refundFakes.order.refundNotifications).hasSize(1);
        assertThat(refundFakes.order.refundNotifications.get(0).status()).isEqualTo("FAILED");
    }

    @Test
    void asyncAcceptReturnsProcessingAndCallbackConvergesWithOrderNotify() throws Exception {
        Payment payment = succeededPayment();
        MockChannelAdapter channel = new MockChannelAdapter(
                MockChannelAdapter.Scenario.SUCCESS, 1500L, true, 10L);
        // spec 041 / T18：渠道网关门面同时承担「退款渠道解析」与「退款渠道单收敛」
        ChannelGateway channelGateway = PaymentTestStack.gatewayOver(channel, paymentAttempts);
        PaymentRefundService paymentRefundService = new PaymentRefundService(
                payments, channelGateway, metrics, new StructuredAuditLogger());
        RefundResultProcessor processor = new RefundResultProcessor(
                refunds, refundFakes.order, refundFakes.ledger,
                channelGateway, refundFakes.payment,
                new NoopBusinessMetrics(), new StructuredAuditLogger(),
                com.payment.payment.application.mq.MqTestSupport.off());
        PaymentAutoRefundService service = new PaymentAutoRefundService(payments,
                new RefundApplicationService(refunds, new LocalPaymentRefundGateway(paymentRefundService),
                        processor, new NoopBusinessMetrics(), new StructuredAuditLogger()),
                metrics);
        // 注入监听：模拟渠道延迟推送权威结果（真实渠道走 HTTP 回调端点，同一收敛路径）。
        // spec 037 / T5：推送目标由 RefundResultListener 改为 Payment 定义的 PaymentResultPort（FR-012 / INV-2）。
        com.payment.payment.application.refund.RefundRpcCallbackService refundCallback =
                new com.payment.payment.application.refund.RefundRpcCallbackService(refunds, processor);
        channel.setPaymentResultPort(new com.payment.payment.application.port.PaymentResultPort() {
            @Override
            public com.payment.payment.application.port.PayNotifyOutcome onChannelPayResult(
                    com.payment.common.dto.channel.ChannelPayNotified notified) {
                throw new UnsupportedOperationException("refund-only test double");
            }

            @Override
            public void onChannelRefundResult(
                    com.payment.common.dto.channel.ChannelRefundNotified notified) {
                refundCallback.handleChannelCallback(notified.refundNo(), notified.status(),
                        notified.channelTransactionId(), notified.reason());
            }
        });

        RefundCommandResponse response = service.refundByOrder(command(payment.getPaymentNo()));

        // 受理在途：命令响应 PROCESSING（order 侧退款单保持 PROCESSING，等回调收口）
        assertThat(response.status()).isEqualTo("PROCESSING");
        assertThat(response.refundNo()).startsWith("PMRF");

        // 渠道异步推送 → 退款收敛 SUCCEEDED + 记账 + 通知 order（轮询等待异步推送落地）
        Refund refund = null;
        for (int i = 0; i < 100 && (refund == null || refund.getStatus() != RefundStatus.SUCCEEDED); i++) {
            Thread.sleep(20L);
            refund = refunds.findByRefundNo(response.refundNo()).orElse(null);
        }
        assertThat(refund).isNotNull();
        assertThat(refund.getStatus()).isEqualTo(RefundStatus.SUCCEEDED);
        assertThat(refundFakes.ledger.postingKeys).hasSize(1);
        assertThat(refundFakes.order.refundNotifications).hasSize(1);
        assertThat(refundFakes.order.refundNotifications.get(0).transactionRefundNo()).isEqualTo("TXRF-AR-1");
        assertThat(refundFakes.order.refundNotifications.get(0).paymentRefundNo()).isEqualTo(response.refundNo());
        // fix：异步受理落 UNKNOWN 的 REFUND 尝试行，随回调权威结果收敛 SUCCEEDED（不再永久滞留 UNKNOWN）
        ChannelOrder refundAttempt = paymentAttempts.findByPaymentNo(payment.getPaymentNo()).stream()
                .filter(a -> ChannelOrder.TYPE_REFUND.equals(a.getAttemptType()))
                .reduce((first, second) -> second)
                .orElseThrow();
        assertThat(refundAttempt.getStatus()).isEqualTo(ChannelOrderStatus.SUCCEEDED);
        assertThat(refundAttempt.getChannelReference()).startsWith("mock-refund-ref-");
    }
}
