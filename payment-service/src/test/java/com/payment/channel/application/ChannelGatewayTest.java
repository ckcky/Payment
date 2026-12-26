package com.payment.channel.application;

import com.payment.channel.application.port.ChannelGateway;

import com.payment.channel.application.spi.ChannelPlugin;
import com.payment.common.core.error.BizException;
import com.payment.common.dto.channel.ChannelPayCommand;
import com.payment.common.dto.channel.ChannelPayReceipt;
import com.payment.common.dto.channel.ChannelPayStatus;
import com.payment.common.dto.channel.ChannelQueryCommand;
import com.payment.common.dto.channel.ChannelQuerySnapshot;
import com.payment.common.dto.channel.ChannelRefundCommand;
import com.payment.common.dto.channel.ChannelRefundReceipt;
import com.payment.common.dto.channel.ChannelRefundStatus;
// spec 041 / T18②：选路上下文从 channel.application.RouteContext 改名迁入 common-dto
// （它是跨边界契约——Payment 侧也要构造它来请求选路）
import com.payment.common.dto.channel.ChannelRouteContext;
import com.payment.common.dto.channel.PaymentScene;
import com.payment.payment.application.PaymentApplicationService;
import com.payment.payment.application.PaymentRefundService;
import com.payment.payment.application.reliability.ChannelQueryService;
import com.payment.payment.application.refund.RefundUnknownQueryScheduler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 渠道网关门面（spec 037 / FR-007 / FR-008 / INV-1 / SC-002）。
 *
 * <h3>两条判据</h3>
 * <ol>
 *   <li><b>行为等价</b>：门面把「先路由、再取实现」的拼装收进网关域，对调用方语义不变
 *       ——按渠道码精确解析、未注册即 {@code INVALID_ARGUMENT}（不静默回落）。</li>
 *   <li><b>结构收口（SC-002）</b>：<b>Payment 侧</b>（{@code com.payment.payment..}）不再持有
 *       {@link ChannelRegistry} / {@link ChannelRouter} / {@link ChannelPlugin}
 *       这三件渠道内部件——字段与构造器参数都不许出现（反射实证，非文本 grep）。</li>
 * </ol>
 *
 * <h3>为什么判据 2 只约束 Payment 侧</h3>
 * <p>038 把渠道网关件整体搬进顶层包 {@code com.payment.channel..}，于是
 * 「谁是 Payment 侧」有了编译期可判定的答案：{@code com.payment.payment..}。
 * 网关域自己的 {@code api} 层（{@code ChannelAdminController} /
 * {@code ChannelPluginCallbackController}）持有 {@link ChannelRegistry} 是<b>域内合法</b>——
 * 它们是网关域对外的 HTTP 入口，不是越过边界的调用方。故本测试反向断言这些类
 * <b>必须</b>落在 {@code com.payment.channel..}，防止「把违规类挪个包就变绿」。</p>
 */
class ChannelGatewayTest {

    private static final String CODE = "MOCK";

    /** Payment 侧：资金动作域。这些类 MUST 只经门面接触渠道网关。 */
    private static final List<Class<?>> PAYMENT_SIDE = List.of(
            PaymentApplicationService.class,
            PaymentRefundService.class,
            ChannelQueryService.class,
            RefundUnknownQueryScheduler.class);
    // spec 041 / T16：原先的 PaymentRetryService 已随「重试环下沉进网关模板方法」而删除
    // （它的职责——内联重试 + 收敛——现在是 DefaultChannelGateway#pay 的一部分），
    // 故本清单相应减一项：清单只列**当前存在**的 Payment 侧类，删掉的类无法再被反射检查。

    /** 网关域的 HTTP 入口：合法持有注册表，但必须归属网关域（防「挪包变绿」）。 */
    private static final List<Class<?>> GATEWAY_API_ENTRY_POINTS = List.of(
            com.payment.channel.api.ChannelAdminController.class,
            com.payment.channel.api.ChannelAvailabilityController.class,
            com.payment.channel.api.ChannelPluginCallbackController.class);

    // ---------- 行为等价 ----------

    @Test
    @DisplayName("pay：按 channelCode 解析后扣款，回执回带网关业务单号")
    void payDelegatesToResolvedChannel() {
        StubChannel channel = new StubChannel(CODE);
        ChannelGateway gateway = new DefaultChannelGateway(new SingleChannelRegistry(channel));

        ChannelPayReceipt receipt = gateway.pay(ChannelPayCommand.of("PM1", 100L, "CNY", CODE));

        assertThat(receipt.status()).isEqualTo(ChannelPayStatus.SUCCESS);
        assertThat(receipt.channelNo())
                .as("回执 MUST 回带渠道网关业务单号（CH+雪花，spec 041 / FR-001）")
                .startsWith("CH");
        assertThat(receipt.channelTransactionId()).isEqualTo("ch-ref-1");
        assertThat(channel.chargeCalls).isEqualTo(1);
        // 门面把 common-dto 契约翻译成渠道域内部件后交给插件（唯一翻译点 toChargeRequest）
        assertThat(channel.lastRequest.paymentNo()).isEqualTo("PM1");
        assertThat(channel.lastRequest.channelCode()).isEqualTo(CODE);
        assertThat(channel.lastRequest.amountMinor()).isEqualTo(100L);
    }

    @Test
    @DisplayName("refund：按 channelCode 解析后退款（INV-6 不重新选路）")
    void refundDelegatesToResolvedChannel() {
        StubChannel channel = new StubChannel(CODE);
        ChannelGateway gateway = new DefaultChannelGateway(new SingleChannelRegistry(channel));

        // spec 041 / T18：门面入参改成 common-dto 契约（插件看到的仍是渠道域内部件）
        ChannelRefundReceipt receipt = gateway.refund(new ChannelRefundCommand(
                "CH-1", "PM1", "PMRF1", 100L, "CNY", CODE, "ch-txn-1", null, null, null));

        assertThat(receipt.status()).isEqualTo(ChannelRefundStatus.SUCCESS);
        assertThat(receipt.channelTransactionId()).isEqualTo("ch-refund-1");
        assertThat(channel.refundCalls).isEqualTo(1);
    }

    @Test
    @DisplayName("query：显式渠道码 + 查询请求 ⇒ 走 queryStatus")
    void queryDelegatesToResolvedChannel() {
        StubChannel channel = new StubChannel(CODE);
        ChannelGateway gateway = new DefaultChannelGateway(new SingleChannelRegistry(channel));

        // spec 041 / T18：门面入参改成 common-dto 契约；快照以 channelNo 回指被查询的渠道单（FR-005）
        ChannelQuerySnapshot snapshot = gateway.query(
                new ChannelQueryCommand("CH-1", "PM1", CODE, "TX1", "idem-1", "ch-txn-1"));

        assertThat(snapshot.status()).isEqualTo(ChannelPayStatus.SUCCESS);
        assertThat(snapshot.channelNo())
                .as("快照 MUST 以 channelNo 回指被查询的网关单（FR-005）")
                .isEqualTo("CH-1");
        // 网关 MUST NOT 编造「0 元」：ChannelResult 不带金额，未读到即 null（口径见 ChannelQuerySnapshot#hasAmount）
        assertThat(snapshot.hasAmount()).isFalse();
        assertThat(channel.queryCalls).isEqualTo(1);
    }

    @Test
    @DisplayName("未注册渠道码 ⇒ INVALID_ARGUMENT（不静默回落 MOCK）")
    void unknownChannelCodeIsRejected() {
        ChannelGateway gateway =
                new DefaultChannelGateway(new SingleChannelRegistry(new StubChannel(CODE)));

        assertThatThrownBy(() -> gateway.pay(ChannelPayCommand.of("PM1", 100L, "CNY", "UNKNOWN")))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("UNKNOWN");
    }

    @Test
    @DisplayName("supportedScenes / registeredChannelCodes：能力查询透传")
    void capabilityQueriesAreDelegated() {
        ChannelGateway gateway =
                new DefaultChannelGateway(new SingleChannelRegistry(new StubChannel(CODE)));

        assertThat(gateway.supportedScenes(CODE)).isEqualTo(Set.of(PaymentScene.WEB));
        assertThat(gateway.registeredChannelCodes()).containsExactly(CODE);
    }

    @Test
    @DisplayName("route：有 Router 走 Router；无 Router（兼容路径）用显式码，缺省 MOCK")
    void routeUsesRouterWhenPresent() {
        ChannelGateway withRouter = new DefaultChannelGateway(
                new SingleChannelRegistry(new StubChannel(CODE)), ctx -> "ROUTED");
        assertThat(withRouter.route(ChannelRouteContext.auto(100L, "CNY"))).isEqualTo("ROUTED");

        ChannelGateway withoutRouter =
                new DefaultChannelGateway(new SingleChannelRegistry(new StubChannel(CODE)), null);
        assertThat(withoutRouter.route(new ChannelRouteContext(100L, "CNY", "ALIPAY"))).isEqualTo("ALIPAY");
        assertThat(withoutRouter.route(ChannelRouteContext.auto(100L, "CNY"))).isEqualTo("MOCK");
    }

    @Test
    @DisplayName("requireRegistered：已注册通过；未注册抛 INVALID_ARGUMENT（与 query 同口径）")
    void requireRegisteredValidatesRegistration() {
        ChannelGateway gateway =
                new DefaultChannelGateway(new SingleChannelRegistry(new StubChannel(CODE)));

        gateway.requireRegistered(CODE); // 已注册：不抛

        assertThatThrownBy(() -> gateway.requireRegistered("UNKNOWN"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("UNKNOWN");
    }

    @Test
    @DisplayName("兼容路径：无注册表 ⇒ supportedScenes 返回 null（调用方据此跳过场景校验，NFR-2）")
    void compatPathWithoutRegistryYieldsNullCapabilities() {
        ChannelGateway gateway = new DefaultChannelGateway(null, null);

        assertThat(gateway.supportedScenes(CODE)).isNull();
        assertThat(gateway.route(new ChannelRouteContext(100L, "CNY", "ALIPAY"))).isEqualTo("ALIPAY");
    }

    // ---------- 结构收口（SC-002） ----------

    @Test
    @DisplayName("门面归属网关域：ChannelGateway 落在 com.payment.channel..（FR-007）")
    void gatewayFacadeResidesInGatewayDomain() {
        assertThat(ChannelGateway.class.getPackageName())
                .as("门面是渠道网关域的对外入口，必须归属网关域")
                .startsWith("com.payment.channel");
    }

    @Test
    @DisplayName("SC-002：Payment 侧不再持有 ChannelRegistry / ChannelRouter / ChannelPlugin")
    void paymentSideHoldsNoChannelInternals() {
        Set<Class<?>> forbidden = Set.of(ChannelRegistry.class, ChannelRouter.class, ChannelPlugin.class);

        for (Class<?> type : PAYMENT_SIDE) {
            List<Class<?>> held = new ArrayList<>();
            for (Field field : type.getDeclaredFields()) {
                held.add(field.getType());
            }
            for (Constructor<?> ctor : type.getDeclaredConstructors()) {
                held.addAll(Arrays.asList(ctor.getParameterTypes()));
            }
            assertThat(held)
                    .as("%s 的字段与构造器参数不得出现渠道内部件（INV-1 / SC-002）", type.getSimpleName())
                    .doesNotContainAnyElementsOf(forbidden);
        }
    }

    @Test
    @DisplayName("防「挪包变绿」：网关域 HTTP 入口必须归属 com.payment.channel..（038 包边界）")
    void gatewayEntryPointsStayInsideGatewayDomain() {
        for (Class<?> type : GATEWAY_API_ENTRY_POINTS) {
            assertThat(type.getPackageName())
                    .as("%s 是网关域的 HTTP 入口，越域即包边界回退", type.getSimpleName())
                    .startsWith("com.payment.channel");
        }
    }

    /** 测试用渠道桩：记录调用次数，恒成功。 */
    private static final class StubChannel implements PaymentChannel {

        private final String code;
        private int chargeCalls;
        private int refundCalls;
        private int queryCalls;
        private ChargeRequest lastRequest;

        private StubChannel(String code) {
            this.code = code;
        }

        @Override
        public String channelCode() {
            return code;
        }

        @Override
        public ChannelResult charge(ChargeRequest request) {
            chargeCalls++;
            lastRequest = request;
            return ChannelResult.success("ch-ref-1");
        }

        @Override
        public ChannelResult refund(RefundRequest request) {
            refundCalls++;
            return ChannelResult.success("ch-refund-1");
        }

        @Override
        public ChannelResult queryStatus(QueryStatusRequest request) {
            queryCalls++;
            return ChannelResult.success("ch-ref-1");
        }

        @Override
        public Set<PaymentScene> supportedScenes() {
            return Set.of(PaymentScene.WEB);
        }
    }
}
