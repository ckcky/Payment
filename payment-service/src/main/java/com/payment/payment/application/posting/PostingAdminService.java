package com.payment.payment.application.posting;

import com.payment.payment.domain.PendingPosting;
import com.payment.payment.domain.PendingPostingRepository;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * 出站失败台账运维入口（spec 034 §9.1 / §12.1；spec 041 / T19 从
 * {@code PendingPostingAdminController} 抽到应用层）。
 *
 * <h3>为什么必须抽出来</h3>
 * <p>改造前 Controller 直接持有 {@code PendingPostingRepository} 并自己编排重放
 * ——违反 FR-009 / SC-009 与四层单向依赖。重放编排（调 replayer、按结果置终态或重置退避、
 * 落库）是<b>业务编排</b>，归应用层；Controller 只剩「收参数 → 调一个方法 → 映射 HTTP 状态」。</p>
 *
 * <h3>人工 replay 语义（spec §12.1）</h3>
 * <p>立即执行一次投递——成功置 REPOSTED（终态）；失败重置 retry_count 重新进入自动退避
 * （ABANDONED 行只有经此入口复活，人工可追溯）。重放不绕过目的地幂等
 * （Ledger 派生键 / order 终态吸收），不产生第二事实。</p>
 *
 * <h3>寻址（spec 041 / T19 B9）</h3>
 * <p>由数值 {@code id} 正名为业务键 {@code idempotencyKey}（ADR-0063）。
 * 台账幂等键 = {@code {eventType}:{sourceId}}，与 {@code UNIQUE(event_type, source_id)}
 * 一一对应 ⇒ 唯一标识一行；字符集为 {@code [A-Z_:]} 与业务单号，URL 路径段安全
 * （{@code :} 在 RFC 3986 的 path segment 中合法）。</p>
 */
@Service
public class PostingAdminService {

    private final PendingPostingRepository repository;
    private final PostingReplayer replayer;
    private final int listLimit;

    public PostingAdminService(PendingPostingRepository repository,
                               PostingReplayer replayer,
                               PostingProperties properties) {
        this.repository = repository;
        this.replayer = replayer;
        this.listLimit = properties.getListLimit();
    }

    /** 人工队列视图（只读聚合，按 status 过滤，id 升序）。 */
    public List<PendingPosting> list(String status) {
        return repository.findByStatus(PendingPosting.PostingStatus.valueOf(status), listLimit);
    }

    /**
     * 人工重放一行台账（REPOSTED 终态行不重放）。
     *
     * <p>返回值让 Controller 能原样映射既有 HTTP 语义（404 / 409 / 200），
     * 不引入全局异常处理器、也不改变任何状态码。</p>
     */
    public ReplayOutcome replay(String idempotencyKey) {
        PendingPosting posting = repository.findByIdempotencyKey(idempotencyKey).orElse(null);
        if (posting == null) {
            return new ReplayOutcome(ReplayResult.NOT_FOUND, null);
        }
        if (posting.getStatus() == PendingPosting.PostingStatus.REPOSTED) {
            return new ReplayOutcome(ReplayResult.ALREADY_REPLAYED, posting);
        }
        try {
            boolean ok = replayer.replay(posting);
            if (ok) {
                posting.applyReplaySuccess();
            } else {
                posting.resetForManualReplay("manual replay returned failure");
            }
        } catch (RuntimeException ex) {
            String reason = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            posting.resetForManualReplay(reason.length() > 512 ? reason.substring(0, 512) : reason);
        }
        repository.update(posting);
        return new ReplayOutcome(ReplayResult.DONE, posting);
    }

    /** 重放结论（Controller 据此映射 HTTP 状态，语义与改造前逐字一致）。 */
    public enum ReplayResult {
        /** 无此幂等键 ⇒ 404。 */
        NOT_FOUND,
        /** 已是 REPOSTED 终态 ⇒ 409（幂等吸收，不重复投递）。 */
        ALREADY_REPLAYED,
        /** 已执行一次投递 ⇒ 200。 */
        DONE
    }

    /** 重放结果载体；{@code posting} 在 {@link ReplayResult#NOT_FOUND} 时为 {@code null}。 */
    public record ReplayOutcome(ReplayResult result, PendingPosting posting) {
    }
}
