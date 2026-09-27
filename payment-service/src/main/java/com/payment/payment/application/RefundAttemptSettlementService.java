package com.payment.payment.application;

import com.payment.channel.application.ChannelOrderService;
import com.payment.channel.application.ChannelOrderServices;
import com.payment.common.dto.channel.ChannelRefundStatus;
import com.payment.channel.domain.ChannelOrder;
import com.payment.channel.domain.ChannelOrderRepository;
import com.payment.channel.domain.ChannelOrderStatus;
import java.util.Comparator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 退款尝试收敛服务（fix：与 {@link com.payment.payment.application.refund.RefundResultProcessor} 三路收敛同源）：
 * 退款取得权威终态（同步终态 / 渠道回调 / resolve）时，把对应 REFUND 尝试行
 * （{@code channel_orders.attempt_type=REFUND}）从 UNKNOWN/ACCEPTED/PENDING 收敛到
 * SUCCEEDED/FAILED——异步受理（UNKNOWN 落库）不再永久滞留。
 *
 * <p>刻意只依赖 {@link ChannelOrderRepository}（不碰渠道 {@code PaymentChannel}）：
 * 若经 {@link PaymentRefundService} 走渠道 bean，会形成
 * mockChannelAdapter → 回调桥 → RefundResultProcessor → 本收敛 → 渠道 的循环依赖。</p>
 *
 * <p><b>Feature 028 / INV-5 / FR-002</b>：本类只需<b>读</b>尝试行做匹配（
 * {@code findByPaymentNo} 找目标行），而写动作（accepted 标记 / 终态迁移）统一经
 * 渠道层端口 {@link ChannelOrderService}——「尝试表的写入口唯一归属渠道层」在本类同样成立。
 * 匹配所需的读仍走仓储（只读不违反 INV-5）。</p>
 *
 * <p>匹配规则：优先按 {@code channelReference} 精确匹配（受理与推送共用同一渠道流水号）；
 * 精确引用存在但无匹配行时（典型：异步受理时渠道未返回引用，尝试行 channel_reference 落 NULL，
 * 回调带引用来收敛），若该支付单<b>恰有一条</b>未收敛（UNKNOWN/ACCEPTED）退款尝试，回退该行并
 * 回填渠道引用（单一在途退款的归属无歧义）；零条或多条未收敛时不臆测归属（只 WARN）。
 * 引用为空（resolve 路径）回退该支付单<b>最近一条未收敛</b>的退款尝试。
 * 终态吸收/重复收敛天然幂等。</p>
 */
@Service
public class RefundAttemptSettlementService {

    private static final Logger log = LoggerFactory.getLogger(RefundAttemptSettlementService.class);

    /** 只读用途：按支付单找出待收敛的尝试行（INV-5 只约束写入口，不禁止读）。 */
    private final ChannelOrderRepository attemptRepository;
    /** 唯一写入口（INV-5）：标记 accepted / 终态迁移 / 回填渠道引用一律经此。 */
    private final ChannelOrderService channelOrderService;

    /** 生产主构造：Spring 必须确定地选它（另有测试用兼容构造，故显式标注）。 */
    @Autowired
    public RefundAttemptSettlementService(ChannelOrderRepository attemptRepository,
                                          ChannelOrderService channelOrderService) {
        this.attemptRepository = attemptRepository;
        this.channelOrderService = channelOrderService;
    }

    /**
     * 兼容构造（Feature 028 / FR-036 / SC-012）：保留既有「只传仓储」签名。
     *
     * <p>内存仓储（{@code InMemoryChannelOrderRepository}）本身实现了写入口端口，
     * 故既有单测零改动。</p>
     */
    public RefundAttemptSettlementService(ChannelOrderRepository attemptRepository) {
        this(attemptRepository, ChannelOrderServices.of(attemptRepository));
    }

    /**
     * 将该支付单的退款尝试收敛到终态。
     *
     * <p><b>spec 041 / T17</b>：入参只说 common-dto 的三档结论（{@link ChannelRefundStatus}）。</p>
     *
     * @param paymentNo        所属支付单号（尝试行的归属锚点）
     * @param channelReference 渠道退款流水号（优先精确匹配；落空且恰有一条未收敛尝试则回退并回填；resolve 路径可能为 null）
     * @param status           渠道三档结论（仅 SUCCESS/FAILURE 有效，UNKNOWN 不收敛）
     * @param reason           失败原因（{@code null} 时取默认文案）
     */
    public void convergeRefundAttempt(String paymentNo, String channelReference,
                                      ChannelRefundStatus status, String reason) {
        if (status == ChannelRefundStatus.UNKNOWN) {
            return; // 未取得权威结论，尝试行保持未收敛态
        }
        List<ChannelOrder> refundAttempts = attemptRepository.findByPaymentNo(paymentNo).stream()
                .filter(a -> ChannelOrder.TYPE_REFUND.equals(a.getAttemptType()))
                .toList();
        ChannelOrder target;
        if (channelReference != null) {
            target = refundAttempts.stream()
                    .filter(a -> channelReference.equals(a.getChannelReference()))
                    .findFirst()
                    .orElse(null);
            if (target == null) {
                target = soleUnconverged(refundAttempts, paymentNo, channelReference, status);
                if (target == null) {
                    return; // 无唯一在途，不臆测归属
                }
            }
        } else {
            // resolve 路径无渠道引用：取最近一条未收敛的退款尝试（按主键 id 最大 = 最后插入）
            target = refundAttempts.stream()
                    .filter(a -> a.getStatus() == ChannelOrderStatus.UNKNOWN
                            || a.getStatus() == ChannelOrderStatus.ACCEPTED)
                    .max(Comparator.comparing(ChannelOrder::getId))
                    .orElse(null);
            if (target == null) {
                log.debug("退款尝试收敛：无可收敛的未终态尝试行 paymentNo={}", paymentNo);
                return;
            }
        }
        // 回退匹配时先回填渠道引用（终态迁移前，终态行不回填）
        boolean refBackfilled = channelReference != null && target.backfillChannelReference(channelReference);
        boolean changed = switch (status) {
            case SUCCESS -> target.succeed();
            case FAILURE -> target.fail(reason == null ? "channel refund failed" : reason);
            case UNKNOWN -> false;
        };
        if (changed || refBackfilled) {
            // INV-5：写入口唯一——经渠道层端口落库，而非直连仓储。
            channelOrderService.save(target);
            log.info("退款尝试已收敛 attemptId={} paymentNo={} channelRef={} -> {}",
                    target.getId(), paymentNo, target.getChannelReference(), target.getStatus());
        } else {
            log.debug("退款尝试收敛被吸收（终态/重复）attemptId={} status={}", target.getId(), target.getStatus());
        }
    }

    /**
     * 精确引用匹配落空时的回退：仅当该支付单恰有一条未收敛退款尝试时 adopt
     * （异步受理无引用的常态）；零条（已收敛过）或多条（归属有歧义）不臆测，返回 null。
     */
    private ChannelOrder soleUnconverged(List<ChannelOrder> refundAttempts, String paymentNo,
                                           String channelReference, ChannelRefundStatus targetStatus) {
        List<ChannelOrder> unconverged = refundAttempts.stream()
                .filter(a -> a.getStatus() == ChannelOrderStatus.UNKNOWN
                        || a.getStatus() == ChannelOrderStatus.ACCEPTED)
                .toList();
        if (unconverged.size() == 1) {
            log.info("退款尝试收敛按唯一在途回退（受理时渠道未返回引用）paymentNo={} channelRef={} attemptId={}",
                    paymentNo, channelReference, unconverged.get(0).getId());
            return unconverged.get(0);
        }
        log.warn("退款尝试收敛未找到匹配行且无唯一在途（不臆测归属）paymentNo={} channelRef={} 未收敛数={} targetStatus={}",
                paymentNo, channelReference, unconverged.size(), targetStatus);
        return null;
    }
}
