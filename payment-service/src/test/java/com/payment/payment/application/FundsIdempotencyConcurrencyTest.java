package com.payment.payment.application;

import com.payment.channel.infra.persistence.InMemoryChannelOrderRepository;
import com.payment.channel.infra.plugins.mock.MockChannelAdapter;
import com.payment.common.core.observability.NoopBusinessMetrics;
import com.payment.common.core.observability.StructuredAuditLogger;
import com.payment.common.dto.channel.ChannelPayStatus;
import com.payment.payment.application.refund.CreateRefundCommand;
import com.payment.payment.application.refund.RefundApplicationService;
import com.payment.payment.application.refund.RefundResultProcessor;
import com.payment.payment.domain.Payment;
import com.payment.payment.domain.PaymentStatus;
import com.payment.payment.domain.Refund;
import com.payment.payment.domain.RefundStatus;
import com.payment.payment.infra.InMemoryPaymentRepository;
import com.payment.payment.infra.InMemoryRefundRepository;
import com.payment.payment.support.PaymentTestStack;
import com.payment.payment.support.RefundTestStack;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * spec 041 / T26：§10 幂等表六条入口的<b>并发与重复吸收</b>回归（SC-005 / INV-004）。
 *
 * <h3>为什么还要补这一类</h3>
 * <p>既有用例几乎全部是<b>顺序重复</b>（第二次调用时「先查」就已命中 ⇒ 提前返回）。
 * 那条路径验证的是「先查命中」；而<b>并发生效的分支</b>是另一条：两个请求同时越过「先查」，
 * 由<b>数据库唯一键</b>在生产判定胜负，输的一方撞 {@link DuplicateKeyException}。
 * 两者返回同一个结果，但只有后者会暴露「撞键后是否立即返回」这类缺陷
 * （payment 侧 2026-09-20 的 FIX-2 正是这一分支的缺陷）。</p>
 *
 * <h3>技法：把竞争钉成确定性（沿用 {@code PaymentPersistenceIdempotentRaceTest}）</h3>
 * <ul>
 *   <li><b>真并发 + 替身补唯一键</b>（建单两条）：内存仓储夹具补上生产才有的
 *       {@code uk_payments_idempotency_key} / {@code uk_refunds_idempotency_key} 语义，
 *       让「同时越过先查」可复现；</li>
 *   <li><b>确定性竞争桩</b>（退款撞键）：用「对手方已抢先提交 + 本次 save 撞键」的仓储桩，
 *       把并发窗口收成一次单线程调用。</li>
 * </ul>
 * <p><b>替身为什么要补唯一键</b>：{@code InMemoryPaymentRepository} /
 * {@code InMemoryRefundRepository} 不建模唯一约束（单线程单测不需要）。
 * 直接拿它跑并发会「两条都插入成功」——那是<b>替身缺约束</b>，不是生产行为。
 * 补上约束才是「替身与生产口径一致」的修法（与 {@code ChannelOrderServiceContractTest}
 * 要求测试桩与生产同口径同理）。</p>
 */
class FundsIdempotencyConcurrencyTest {

    private static final int THREADS = 8;
    private static final String ORDER_NO = "order-1";

    // ---------------------------------------------------------------- 建单（支付）

    /**
     * 补上生产 {@code uk_payments_idempotency_key} 语义的内存仓储。
     *
     * <p>只锁「按幂等键读 + 插入」这一段（生产由唯一索引在插入时判定胜负），
     * 带主键的更新 {@code save} 不参与——与唯一索引的作用点一致。</p>
     */
    private static final class UniqueKeyPaymentRepository extends InMemoryPaymentRepository {

        private final Object uniqueKeyLock = new Object();

        @Override
        public Optional<Payment> findByIdempotencyKey(String idempotencyKey) {
            synchronized (uniqueKeyLock) {
                return super.findByIdempotencyKey(idempotencyKey);
            }
        }

        @Override
        public Payment save(Payment payment) {
            synchronized (uniqueKeyLock) {
                if (payment.getId() == null
                        && super.findByIdempotencyKey(payment.getIdempotencyKey()).isPresent()) {
                    throw new DuplicateKeyException(
                            "uk_payments_idempotency_key: " + payment.getIdempotencyKey());
                }
                return super.save(payment);
            }
        }
    }

    /** 记录记账调用（并发下 MUST 用同步容器，否则计数本身会失真）。 */
    private static final class RecordingLedger implements LedgerPostingGateway {

        final List<String> postingKeys = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void postPaymentCapture(PaymentCaptureFacts facts) {
            postingKeys.add("PAYMENT_CAPTURE:" + facts.paymentNo());
        }
    }

    @Test
    @DisplayName("建单并发：8 线程同幂等键 ⇒ 恰好 1 笔支付 / 1 条渠道单 / 1 次记账 / 1 次通知 [SC-005][INV-004]")
    void concurrentCreateWithSameIdempotencyKeyProducesExactlyOneFundSideEffect() throws Exception {
        UniqueKeyPaymentRepository payments = new UniqueKeyPaymentRepository();
        InMemoryChannelOrderRepository orders = new InMemoryChannelOrderRepository();
        RecordingLedger ledger = new RecordingLedger();
        PaymentTestStack.RecordingOrderGateway order = new PaymentTestStack.RecordingOrderGateway();
        PaymentApplicationService service = new PaymentApplicationService(payments,
                new PaymentPersistence(payments), order, ledger, new NoopBusinessMetrics(),
                new StructuredAuditLogger(),
                PaymentTestStack.gatewayOver(new MockChannelAdapter(), orders));

        List<Payment> results = runConcurrently(THREADS,
                () -> service.createPaymentIntent(command("idem-same")));

        assertThat(results).hasSize(THREADS);
        assertThat(results).allSatisfy(p -> assertThat(p.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED));
        assertThat(results.stream().map(Payment::getPaymentNo).distinct().count())
                .as("8 个线程 MUST 拿到同一笔支付单")
                .isEqualTo(1L);
        assertThat(payments.findByOrderNo(ORDER_NO)).hasSize(1);
        assertThat(orders.findByPaymentNo(results.get(0).getPaymentNo()))
                .as("Payment 1:1 渠道单：重放 MUST NOT 产生第二条渠道单")
                .hasSize(1);
        assertThat(ledger.postingKeys).as("重复请求不得产生第二套分录").hasSize(1);
        assertThat(order.succeededRequests).as("重复请求不得二次通知 order").hasSize(1);
    }

    @Test
    @DisplayName("反证（防门禁空转）：8 线程不同幂等键 ⇒ 8 笔独立支付，幂等不得误杀 [SC-005]")
    void concurrentCreateWithDistinctIdempotencyKeysCreatesEightPayments() throws Exception {
        UniqueKeyPaymentRepository payments = new UniqueKeyPaymentRepository();
        InMemoryChannelOrderRepository orders = new InMemoryChannelOrderRepository();
        PaymentApplicationService service = new PaymentApplicationService(payments,
                new PaymentPersistence(payments), new PaymentTestStack.RecordingOrderGateway(),
                new RecordingLedger(), new NoopBusinessMetrics(), new StructuredAuditLogger(),
                PaymentTestStack.gatewayOver(new MockChannelAdapter(), orders));

        AtomicInteger seq = new AtomicInteger();
        List<Payment> results = runConcurrently(THREADS,
                () -> service.createPaymentIntent(command("idem-" + seq.incrementAndGet())));

        assertThat(payments.findByOrderNo(ORDER_NO)).as("8 个不同幂等键 MUST 各建一笔").hasSize(THREADS);
        assertThat(results.stream().map(Payment::getPaymentNo).distinct().count()).isEqualTo(THREADS);
        assertThat(results).allSatisfy(p -> assertThat(p.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED));
    }

    // ---------------------------------------------------------------- 建单（退款）

    /**
     * 并发退款受理夹具：补上生产 {@code uk_refunds_idempotency_key} 与
     * {@code refund_intake_locks} 的串行化语义。
     *
     * <p>生产里这两件事都由数据库承担（唯一索引 + 受理排他锁），内存替身缺了它们，
     * 并发下会「两条都插入成功」，测的不是生产行为。这里按 payment 侧同一原则补齐。</p>
     */
    private static final class SerializedIntakeRefundRepository extends InMemoryRefundRepository {

        private final Object intakeLock = new Object();

        @Override
        public void lockForIntake(String paymentNo) {
            // 生产由 refund_intake_locks 的排他锁串行化整段受理；此处由下方
            // findByIdempotencyKey / save 的同监视器同步近似同一序列化效果。
        }

        @Override
        public Optional<Refund> findByIdempotencyKey(String idempotencyKey) {
            synchronized (intakeLock) {
                return super.findByIdempotencyKey(idempotencyKey);
            }
        }

        @Override
        public Refund save(Refund refund) {
            synchronized (intakeLock) {
                if (refund.getId() == null
                        && super.findByIdempotencyKey(refund.getIdempotencyKey()).isPresent()) {
                    throw new DuplicateKeyException(
                            "uk_refunds_idempotency_key: " + refund.getIdempotencyKey());
                }
                return super.save(refund);
            }
        }
    }

    private static RefundApplicationService refundService(RefundTestStack stack,
                                                          InMemoryRefundRepository refunds) {
        return new RefundApplicationService(refunds, stack.payment,
                new RefundResultProcessor(refunds, stack.order, stack.ledger, stack.channelGateway,
                        stack.payment, new NoopBusinessMetrics(), new StructuredAuditLogger(),
                        com.payment.payment.application.mq.MqTestSupport.off()),
                new NoopBusinessMetrics(), new StructuredAuditLogger());
    }

    @Test
    @DisplayName("退款并发：8 线程同幂等键 ⇒ 恰好 1 笔退款 + 1 次渠道退款调用（H1 / SC-005）")
    void concurrentRefundWithSameIdempotencyKeyCallsChannelExactlyOnce() throws Exception {
        SerializedIntakeRefundRepository refunds = new SerializedIntakeRefundRepository();
        RefundTestStack stack = new RefundTestStack();
        RefundApplicationService service = refundService(stack, refunds);

        List<Refund> results = runConcurrently(THREADS, () -> service.createRefund(refundCommand("TXRF-same")));

        assertThat(results).hasSize(THREADS);
        assertThat(results.stream().map(Refund::getId).distinct().count())
                .as("8 个线程 MUST 拿到同一笔退款执行单（PMRF）")
                .isEqualTo(1L);
        assertThat(stack.payment.attemptRequests)
                .as("重复退款命令 MUST NOT 产生第二次渠道退款调用（INV-004）")
                .hasSize(1);
        assertThat(stack.ledger.postingKeys).as("重复退款不得产生第二套分录").hasSize(1);
    }

    @Test
    @DisplayName("退款撞唯一键：对手方已提交 ⇒ 立即回放库内退款单，不再推进、不再调渠道 [INV-004][FIX-2 同族]")
    void duplicateKeyOnRefundReplaysStoredRefundAndReturnsImmediately() {
        Refund winner = new Refund("order-1", "PM-1", "user-1", 500L, "CNY", "customer",
                "TXRF-race", List.of(), "TXRF-race", "TX-1");
        RaceLosingRefundRepository refunds = new RaceLosingRefundRepository(winner);
        RefundTestStack stack = new RefundTestStack();
        RefundApplicationService service = refundService(stack, refunds);
        RefundStatus statusBefore = winner.getStatus();

        Refund replayed = service.createRefund(refundCommand("TXRF-race"));

        assertThat(replayed).as("撞键后 MUST 回放库内那一行，而不是本次新建的对象")
                .isSameAs(winner);
        assertThat(stack.payment.attemptRequests)
                .as("撞键即重复命令：回放路径 MUST NOT 再发起渠道退款")
                .isEmpty();
        assertThat(replayed.getStatus())
                .as("回放不得推进库内退款单的状态机（推进会把「已受理」变成第二次资金动作）")
                .isEqualTo(statusBefore);
    }

    /**
     * 「并发对手方已抢先提交」的退款仓储：本次请求读到的是<b>提交前</b>的空，
     * 落库时才撞唯一键——这正是 {@code insertNew} 捕获 {@link DuplicateKeyException}
     * 那一刻的库内状态（与 {@code PaymentPersistenceIdempotentRaceTest} 同一钉法）。
     */
    private static final class RaceLosingRefundRepository extends InMemoryRefundRepository {

        private final Refund winner;
        private boolean loserHasRead;

        RaceLosingRefundRepository(Refund winner) {
            this.winner = winner;
        }

        @Override
        public Optional<Refund> findByIdempotencyKey(String idempotencyKey) {
            if (!loserHasRead) {
                loserHasRead = true;      // 并发下「先查」时对手方尚未提交
                return Optional.empty();
            }
            return Optional.of(winner);   // 撞键后回查：对手方那一行
        }

        @Override
        public Refund save(Refund refund) {
            throw new DuplicateKeyException("uk_refunds_idempotency_key: " + refund.getIdempotencyKey());
        }
    }

    // ---------------------------------------------------------------- 回调

    @Test
    @DisplayName("回调重复投递 3 次 ⇒ 恰好一次记账 + 一次通知（至少一次投递被吸收）[SC-005][INV-002]")
    void repeatedCallbackIsAbsorbedIntoExactlyOneLedgerFact() {
        PaymentTestStack stack = new PaymentTestStack();
        Payment payment = stack.appService(new MockChannelAdapter(MockChannelAdapter.Scenario.TIMEOUT))
                .createPaymentIntent(stack.command("k-cb"));
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.UNKNOWN);

        RecordingLedger ledger = new RecordingLedger();
        PaymentResultProcessor processor = new PaymentResultProcessor(stack.payments, stack.gateway,
                stack.order, ledger, new NoopBusinessMetrics());

        processor.applyAndNotify(payment.getPaymentNo(), ChannelPayStatus.SUCCESS, "ref-1", null);
        processor.applyAndNotify(payment.getPaymentNo(), ChannelPayStatus.SUCCESS, "ref-1", null);
        processor.applyAndNotify(payment.getPaymentNo(), ChannelPayStatus.SUCCESS, "ref-1", null);

        assertThat(stack.payments.findByPaymentNo(payment.getPaymentNo()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(ledger.postingKeys).as("重复回调 MUST NOT 产生第二套分录").hasSize(1);
        assertThat(stack.order.succeededRequests).as("重复回调 MUST NOT 二次通知 order").hasSize(1);
    }

    // ---------------------------------------------------------------- 夹具

    private static CreatePaymentCommand command(String idempotencyKey) {
        return new CreatePaymentCommand("txn-1", ORDER_NO, "user-1", 100L, "CNY", idempotencyKey,
                "mock", "M001");
    }

    private static CreateRefundCommand refundCommand(String transactionRefundNo) {
        return new CreateRefundCommand("order-1", "PM-1", "user-1", 500L, "CNY", "customer",
                "legacy-ignored", List.of(), "TX-1", transactionRefundNo);
    }

    /**
     * N 线程同时起跑（{@code CountDownLatch} 起跑门），收集全部返回值。
     *
     * <p>断言一律落在<b>仓储 / 记录式网关</b>上（{@code ConcurrentHashMap} 或同步容器），
     * 不落在被测聚合自身——聚合不是线程安全容器，读它等于测巧合。</p>
     */
    private static <T> List<T> runConcurrently(int threads, Callable<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
