package com.payment.payment.application.reliability;

import com.payment.channel.application.port.ChannelGateway;
import com.payment.common.core.observability.BusinessMetrics;
import com.payment.common.dto.channel.ChannelTarget;
import com.payment.payment.domain.Payment;
import com.payment.payment.domain.PaymentRepository;
import com.payment.payment.domain.PaymentStatus;
import java.time.Instant;
import org.springframework.stereotype.Component;

/**
 * 超时收敛（ADR-0004 / spec US1）：扫描处于 PROCESSING 且当前渠道交互发起时间超过阈值（默认 30s）的支付，
 * 统一推进为 UNKNOWN（原因 TIMEOUT）。
 *
 * <p>不猜成败、绝不触发成功回写（沿用 002 边界 / FR-001/FR-002）：订单保持待支付、交易保持可收敛状态。</p>
 *
 * <p>幂等与「最多一次」：仅 {@code findByStatus(PROCESSING)} 的支付被考量，已终态 / 已 UNKNOWN 自然排除；
 * 迁移经支付状态机唯一入口 {@link Payment#markUnknown(String)}，并发冲突由仓储乐观锁保护。</p>
 *
 * <h3>spec 041 / T18：渠道单事实经门面（INV-003）</h3>
 * <p>改造前本类持有 {@code ChannelOrderRepository} 并按 {@code channelNo} 读渠道单取
 * {@code requestedAt}——那是 <b>Payment 读 ChannelOrder</b>，违反 INV-003。
 * 现在只经 {@link ChannelGateway#channelOrderTarget} 取「本次交互何时发起」这一个事实。</p>
 */
@Component
public class TimeoutScanner {

    private static final String MODULE = "payment";
    private static final String TIMEOUT_REASON = "TIMEOUT";

    private final PaymentRepository paymentRepository;
    /** 渠道网关门面（spec 041 / T18）：渠道单事实的唯一入口。 */
    private final ChannelGateway channelGateway;
    private final BusinessMetrics metrics;
    private final ReliabilityConfig config;

    public TimeoutScanner(PaymentRepository paymentRepository,
                          ChannelGateway channelGateway,
                          BusinessMetrics metrics,
                          ReliabilityConfig config) {
        this.paymentRepository = paymentRepository;
        this.channelGateway = channelGateway;
        this.metrics = metrics;
        this.config = config;
    }

    /** 扫描一次，返回本次实际收敛为 UNKNOWN 的支付数量。 */
    public int scan(Instant now) {
        Instant threshold = now.minus(config.getTimeout());
        int timedOut = 0;
        for (Payment payment : paymentRepository.findByStatus(PaymentStatus.PROCESSING)) {
            if (payment.getCurrentChannelNo() == null) {
                continue;
            }
            // spec 041 / T16+T20：按渠道单**业务单号**反查（payments 不再持有 channel_orders.id）。
            // spec 041 / T18：反查经门面；只取 requestedAt 一个事实，不接触渠道单聚合。
            Instant requestedAt = channelGateway.channelOrderTarget(payment.getCurrentChannelNo())
                    .map(ChannelTarget::requestedAt)
                    .orElse(null);
            if (requestedAt == null || !requestedAt.isBefore(threshold)) {
                continue;
            }
            if (payment.markUnknown(TIMEOUT_REASON)) {
                paymentRepository.save(payment);
                metrics.counter("payment.timeout", 1.0, "module", MODULE);
                timedOut++;
            }
        }
        return timedOut;
    }
}
