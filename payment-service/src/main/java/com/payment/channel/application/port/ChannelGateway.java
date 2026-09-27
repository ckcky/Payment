package com.payment.channel.application.port;

// ⚠️ 本接口的两个静态工厂（none / ofSingleChannel）需要构造 DefaultChannelGateway，
// 因此 port 包**内部**依赖 channel.application 的实现类。这是刻意的取舍：
//   这两个工厂的全部 6 个调用点都在 **Payment 侧**（其中 4 个是生产代码）。若把工厂移到
//   channel.application，Payment 就必须 import com.payment.channel.application.* ——
//   直接违反 INV-003 / ADR-0084 plan §2「Payment 禁止依赖 Channel 的其他 application 类型」。
//   留在 port 接口上，Payment 只见 com.payment.channel.application.port.ChannelGateway，
//   编译期看不到 DefaultChannelGateway，边界因此成立。代价是 port → impl 的包内反向依赖，
//   属 Channel 域内部事务，不跨越域边界。
import com.payment.channel.application.ChannelRegistry;
import com.payment.channel.application.ChannelRouter;
import com.payment.channel.application.DefaultChannelGateway;
import com.payment.channel.application.PaymentChannel;
import com.payment.channel.application.RouteContext;
import com.payment.common.core.dye.DyeMode;
import com.payment.common.dto.channel.ChannelPayCommand;
import com.payment.common.dto.channel.ChannelPayReceipt;
import com.payment.common.dto.channel.ChannelPayStatus;
import com.payment.common.dto.channel.ChannelQueryCommand;
import com.payment.common.dto.channel.ChannelQuerySnapshot;
import com.payment.common.dto.channel.ChannelRefundCommand;
import com.payment.common.dto.channel.ChannelRefundReceipt;
import com.payment.common.dto.channel.PaymentScene;

import java.util.Optional;
import java.util.Set;

/**
 * 渠道网关门面（spec 037 / FR-007 / FR-008 / INV-1 / SC-002）。
 *
 * <p>把渠道网关做成<b>进程内微服务</b>：Payment 侧只面对这一个入口，
 * {@link ChannelRegistry} / {@link ChannelRouter} / {@link PaymentChannel}（及其插件化扩展）
 * 成为渠道网关域的<b>私有实现</b>——Payment 不再自己拼装「先路由、再取实现」。</p>
 *
 * <h3>为什么需要门面（改造前的形态）</h3>
 * <p>改造前 Payment 侧有 6 处自己写 {@code channelRegistry.resolve(channelCode)}，
 * 意味着「渠道网关内部是 Router + Registry + Plugin 三件套」这件事对 Payment
 * <b>完全透明</b>——那不是微服务边界，只是「同层代码分了个包」：网关内核一改，
 * Payment 跟着改。</p>
 *
 * <p><b>与 038 的关系</b>：038 把渠道网关件整体搬进顶层包 {@code com.payment.channel..}，
 * 建立了<b>物理包边界</b>；本门面在此之上补<b>调用边界</b>——包边界只保证「Payment 不编译依赖
 * 渠道实现类」这一件事需要靠人守，门面把「Payment 能用渠道域做什么」收敛成少数几个方法。</p>
 *
 * <h3>方法族</h3>
 * <ul>
 *   <li>{@link #pay}：<b>扣款模板方法</b>（spec 041 / T16 / FR-004）——入向说 common-dto 的
 *       {@link ChannelPayCommand}，出向说 {@link ChannelPayReceipt}，渠道单的开立与收敛
 *       全部收在渠道域内；</li>
 *   <li>{@link #refund} / {@link #query}：反向路径入口（spec 041 / T18 迁移其契约口径）；</li>
 *   <li>{@link #route}：正向选路（只产出渠道码，不接触渠道协议）——Payment 需要在<b>建单之前</b>
 *       拿到最终渠道码参与幂等键与落库（FR-023），故选路也必须经门面；</li>
 *   <li>{@link #recordedChannelCode}：只读回带（幂等重放路径需要「首次那笔的真实渠道码」，
 *       而 {@code payments} 表不持有该列）；</li>
 *   <li>{@link #supportedScenes} / {@link #registeredChannelCodes}：编排层与只读管理端点需要的
 *       能力查询。</li>
 * </ul>
 *
 * <h3>行为零变化（NFR-2）</h3>
 * <p>本门面是<b>机械替换</b>：解析语义、未注册时的错误、路由回落规则与改造前逐字一致。</p>
 */
public interface ChannelGateway {

    /**
     * 正向选路：给定上下文选出一个<b>已注册</b>的渠道码（大写）。
     *
     * <p>只产出 {@code channelCode} 字符串，不接触渠道协议。无 Router（兼容构造）时回落为
     * 「调用方显式指定的渠道码，缺省 {@code MOCK}」——与改造前
     * {@code PaymentApplicationService#resolveChannelCode} 的兼容分支逐字一致。</p>
     */
    String route(RouteContext context);

    /**
     * 扣款（spec 041 / T16 模板方法，FR-004 / FR-002）。
     *
     * <p>固定执行：<b>命令校验 → 幂等创建/复用渠道单 → 定位插件 → 外部调用（含内联重试）
     * → 收敛 → 返回回执</b>。四件事的归属因此明确：</p>
     * <ul>
     *   <li><b>渠道单</b>（{@code channel_orders}）由渠道域自己开、自己收敛、自己落库
     *       ——Payment 既不 new、不 save，也不调渠道单服务（INV-003）；</li>
     *   <li><b>幂等</b>：Payment 1:1 ChannelOrder 的幂等键是 {@code paymentNo}，
     *       同一支付单重复调用 MUST 复用同一条渠道单，绝不新建第二条；</li>
     *   <li><b>重试</b>：可重试性只看通信响应码，而回执刻意不携带响应码
     *       （见 {@code ChargeRetryPolicy} 的 javadoc），故重试环只能留在渠道域；</li>
     *   <li><b>收敛只发生一次</b>：携带本次真实的重试次数一次性落库（ADR-0013
     *       「重试不落库，最终一次性写入」）。</li>
     * </ul>
     *
     * <p><b>凭证语义（INV-6）</b>：回执携带 {@code credential} 即「渠道已受理、买家尚未付款」
     * ——此时渠道单<b>不</b>收敛（保持待付款），调用方 MUST NOT 走成功路径。</p>
     *
     * @param command 扣款指令（{@code channelCode} 由调用方按 {@link #route} 结果给定，
     *                门面<b>不</b>重新选路：换渠道扣款等于用别人的流水号去收钱）
     */
    ChannelPayReceipt pay(ChannelPayCommand command);

    /**
     * 退款（spec 041 / T18 出向契约迁移）：入向说 common-dto 的 {@link ChannelRefundCommand}，
     * 出向说 {@link ChannelRefundReceipt}。
     *
     * <p><b>INV-6 / INV-007</b>：退款是反向路径，渠道码来自 {@code channel_orders.channel_code}
     * 已记录的值（即 {@code command.channelCode()}），门面 <b>MUST NOT</b> 重新选路
     * ——退款换渠道 = 钱退错地方。</p>
     *
     * <h3>为什么渠道码在命令里而不是单独一个形参</h3>
     * <p>与 {@link #pay} 同口径：渠道码是<b>命令的一部分</b>（「去哪家退」与「退哪一笔」不可分）。
     * 拆成两个形参会造出「用 A 渠道的实现配 B 渠道的单号」这种可表达但无意义的组合。</p>
     *
     * @param command 退款指令（{@code channelNo} / {@code paymentNo} / {@code refundNo} /
     *                {@code channelCode} 必填）
     * @param mode    本次调用应使用的模态（通常取自渠道单行的落库值）；{@code null} 表示不覆盖
     */
    ChannelRefundReceipt refund(ChannelRefundCommand command, DyeMode mode);

    /**
     * 主动查询（spec 041 / T18 出向契约迁移）：入向说 common-dto 的 {@link ChannelQueryCommand}
     * （<b>以 {@code channelNo} 为主键</b>，FR-005），出向说 {@link ChannelQuerySnapshot}。
     *
     * <p>按<b>已记录</b>的渠道码精确解析渠道实现后调用（INV-6，同样禁止重新选路）。</p>
     *
     * <p><b>快照的金额/币种可能为 {@code null}</b>：网关只回带渠道回执里<b>确实读到</b>的东西，
     * 「没读到」与「读到 0 元」语义完全不同（{@link ChannelQuerySnapshot#hasAmount()}）。</p>
     */
    ChannelQuerySnapshot query(ChannelQueryCommand command, DyeMode mode);

    /**
     * 退款（沿用当前染色上下文，不额外施加模态）：{@link #refund(ChannelRefundCommand, DyeMode)}
     * 的 {@code mode == null} 便捷形态。
     *
     * <h3>为什么模态要经门面传，而不是调用方自己包染色上下文</h3>
     * <p>反向路径（退款 / 主动查询 / 超时扫描）没有入站 HTTP 请求，染色 ThreadLocal 为空，
     * 必须用 {@code channel_orders.extra_json} 里<b>落库的模态</b>包裹渠道调用——
     * 不包裹的话，沙箱支付单的退款会退化成走 mock 渠道，<b>原渠道的钱根本没退</b>。
     * 改造前这段包裹散落在 Payment 侧的三个类里（各自 {@code DyeContext.callWith}），
     * 等于把「模态怎么判定」这个渠道域的知识漏给了 Payment。收进门面后，
     * Payment 只回答「这一笔当初记的是哪种模态」，<b>怎么用</b>由网关域决定。</p>
     */
    default ChannelRefundReceipt refund(ChannelRefundCommand command) {
        return refund(command, null);
    }

    /** 主动查询（不额外施加模态）：{@link #query(ChannelQueryCommand, DyeMode)} 的便捷形态。 */
    default ChannelQuerySnapshot query(ChannelQueryCommand command) {
        return query(command, null);
    }

    // spec 041：原 `isSandboxRequest()` 探针已删除。
    // 它当时服务于「Payment 侧按模态分叉（mock 收银台要不要延迟扣款）」——但那本身就是
    // 渠道域的知识，spec 041 已把整段判断下沉为 ChargeDispatchPolicy。
    // 探针随之成为死代码：留着只会让「Payment 还能问模态」这个错误印象继续存在。

    /**
     * 该渠道支持的支付场景。
     *
     * <p><b>兼容路径返回 {@code null}</b>：无注册表时（既有测试的兼容构造）无法回答能力问题，
     * 调用方据此<b>跳过</b>场景校验——与改造前 {@code channelRegistry == null} 的判据逐字等价
     * （NFR-2：不新增行为）。</p>
     */
    Set<PaymentScene> supportedScenes(String channelCode);

    /** 当前已注册的全部渠道码（大写、不可变；只读管理端点与错误信息拼装用）。 */
    Set<String> registeredChannelCodes();

    /**
     * 该支付单<b>已记录</b>的渠道码（只读回带；幂等重放路径用）。
     *
     * <p>渠道身份记在 {@code channel_orders.channel_code}，而 {@code payments} 表无该列。
     * 幂等重复请求返回首次结果时，调用方若回显自己请求里的 {@code channelCode}，
     * 在「不指定渠道、由 Router 选路」的场景下会得到 {@code null}——收银台与排障都会拿到错误信息
     * （Feature 028 / FR-027）。</p>
     *
     * <p>本方法<b>只读</b>且只回带一个字符串：调用方因此不必持有渠道单仓储
     * （那会让 Payment 直接读 ChannelOrder，违反 INV-003）。</p>
     *
     * @return 已记录的渠道码；该支付单尚无渠道单、或行上渠道码为空时返回
     *         {@link Optional#empty()}（由调用方决定回落到路由结果）
     */
    Optional<String> recordedChannelCode(String paymentNo);

    /**
     * 收敛渠道单（spec 041 / T17 / FR-004）：把跨域三档结论落进渠道单状态机。
     *
     * <h3>为什么它必须是一个门面方法（而不是 Payment 自己调 ChannelOrderService）</h3>
     * <p>渠道单是渠道域的聚合：它的载入、收敛与落库是渠道域内部事务。ADR-0084 plan §2 明确
     * 「Payment 可依赖 {@code channel.application.port.ChannelGateway} 与共享 DTO；
     * <b>禁止</b>依赖 Channel 的其他 application 类型、domain…」——而
     * {@code ChannelOrderService} 与 {@code ChannelOrder} 正是那两类。Payment 侧此前
     * （{@code PaymentResultProcessor}）直接调渠道单服务并读聚合取渠道码，等于把渠道单的
     * 生命周期编排写进资金动作域（INV-003）。收进门面后 Payment 只回答
     * 「哪条渠道单 + 什么结论」，<b>怎么收敛</b>由渠道域决定。</p>
     *
     * <h3>为什么返回值是渠道码</h3>
     * <p>账本记账需要渠道身份，而它的权威值在 {@code channel_orders.channel_code}。
     * 让调用方为此回读渠道单（或依赖回调报文里的渠道码）都会引入第二个事实源；
     * 由本方法在收敛的同一个往返里回带，口径唯一。</p>
     *
     * @param channelNo        渠道单业务单号（取自 {@code payments.channel_no}，ADR-0063）
     * @param status           跨域三档结论
     * @param channelReference 渠道交易号（可为 {@code null}：UNKNOWN 时渠道未读到）
     * @param reason           失败/无结论原因
     * @param retries          本次交互实际发生的重试轮次（回调路径恒 0，ADR-0013）
     * @return 该渠道单的渠道码（权威值，账本记账用）
     */
    String convergeChannelOrder(String channelNo, ChannelPayStatus status,
                                String channelReference, String reason, int retries);

    /**
     * 反向路径的<b>先验校验</b>（INV-6）：确认该渠道码可解析，未注册即抛
     * {@code INVALID_ARGUMENT}（与 {@link #query} 同一错误口径）。
     *
     * <p><b>为什么需要单独一个校验方法</b>：{@code ChannelQueryService#queryOnce} 必须在
     * <b>消耗一次查询次数之前</b>确认「渠道码可解析」——{@code channel_orders} 行存在但
     * {@code channel_code} 已未注册（渠道下线/配置变更）属于脏数据，它 MUST NOT 计入
     * {@code payments.query_attempts}，否则脏数据会自己把查询预算耗光、掩盖真实原因。
     * 若把校验推迟到 {@link #query} 内部，那次计数就已经落库了。</p>
     *
     * <p>解析本身仍由 {@link #query} 在真正调用时完成；本方法只回答「可不可以」。</p>
     */
    void requireRegistered(String channelCode);

    // ---------- 兼容构造工厂（既有测试的注入形态，NFR-2 零改动） ----------

    /**
     * 兼容路径：<b>无注册表、无 Router</b> 的门面。
     *
     * <p>语义与改造前「{@code channelRegistry == null} + {@code channelRouter == null}」逐字等价：
     * {@link #route} 用显式码、缺省 {@code MOCK}；{@link #supportedScenes} 返回 {@code null}
     * 让调用方跳过场景校验。三通道方法在此形态下无意义（会抛
     * {@link IllegalStateException}）——既有该路径的渠道调用并不经门面，而是走
     * {@code PaymentRetryService}。</p>
     */
    static ChannelGateway none() {
        return new DefaultChannelGateway((ChannelRegistry) null, (ChannelRouter) null);
    }

    /**
     * 兼容路径：<b>单通道</b>门面（既有测试只关心一个渠道）。
     *
     * <p>语义与改造前 {@code singleChannelRegistry(channel)} + {@code identityRouter(channel)}
     * 两个垫片等价。</p>
     */
    static ChannelGateway ofSingleChannel(PaymentChannel singleChannel) {
        return new DefaultChannelGateway(singleChannel);
    }
}
