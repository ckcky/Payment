package com.payment.payment.api;

import com.payment.payment.application.posting.PostingAdminService;
import com.payment.payment.domain.PendingPosting;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 出站失败台账管理端点（spec 034 §9.1 / §12.1；spec 041 / T19 去 Repository + B9 正名）。
 *
 * <p>守卫：复用 {@code ResolveAuthorizationInterceptor}（X-Admin-Token，WebConfig 注册
 * {@code /internal/payments/pending-postings/**}）——与 {@code resolve} 人工收敛同风格（spec §1.1#5 先例）；
 * 启用鉴权但未配置 token 时 503 锁死。</p>
 *
 * <h3>职责边界（FR-009 / SC-009）</h3>
 * <p>改造前本类直接持有 {@code PendingPostingRepository} 并自己编排重放。编排已抽到
 * {@link PostingAdminService}，本类只剩「收参数 → 调一个方法 → 映射 HTTP 状态」，
 * 且 404 / 409 / 200 三种结果的状态码与改造前<b>逐字一致</b>（不引入全局异常处理器）。</p>
 *
 * <h3>寻址正名（spec 041 / T19 B9）</h3>
 * <p>{@code POST /internal/payments/pending-postings/{id}/replay}
 * → <b>{@code POST /internal/payments/pending-postings/{idempotencyKey}/replay}</b>。
 * 数值 {@code id} 违反 ADR-0063；台账幂等键 {@code {eventType}:{sourceId}} 与
 * {@code UNIQUE(event_type, source_id)} 一一对应，是这一行的业务身份。
 * 响应 DTO 随之移除 {@code id}（ADR-0084 决策 3：禁止数值主键跨 HTTP）。</p>
 */
@RestController
@RequestMapping("/internal/payments/pending-postings")
public class PendingPostingAdminController {

    private final PostingAdminService adminService;

    public PendingPostingAdminController(PostingAdminService adminService) {
        this.adminService = adminService;
    }

    /** 人工队列视图（只读聚合，按 status 过滤，id 升序）。 */
    @GetMapping
    public List<PendingPostingResponse> list(
            @RequestParam(name = "status", defaultValue = "PENDING") String status) {
        return adminService.list(status).stream()
                .map(PendingPostingResponse::from)
                .toList();
    }

    /** 人工重放一行台账（REPOSTED 终态行不重放 → 409；无此幂等键 → 404）。 */
    @PostMapping("/{idempotencyKey}/replay")
    public ResponseEntity<PendingPostingResponse> replay(@PathVariable String idempotencyKey) {
        PostingAdminService.ReplayOutcome outcome = adminService.replay(idempotencyKey);
        return switch (outcome.result()) {
            case NOT_FOUND -> ResponseEntity.notFound().build();
            case ALREADY_REPLAYED -> ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(PendingPostingResponse.from(outcome.posting()));
            case DONE -> ResponseEntity.ok(PendingPostingResponse.from(outcome.posting()));
        };
    }

    /**
     * 台账行视图（不含载荷原文——payload 可能很大，需要时按 {@code idempotencyKey} 精确查库）。
     *
     * <p>不含数值 {@code id}：ADR-0084 决策 3 / ADR-0063。业务身份是 {@code idempotencyKey}，
     * 它已在响应里，调用方不需要第二把钥匙。</p>
     */
    public record PendingPostingResponse(String eventType, String sourceType, String sourceId,
                                         String idempotencyKey, String failReason,
                                         int retryCount, String status) {

        static PendingPostingResponse from(PendingPosting posting) {
            return new PendingPostingResponse(posting.getEventType(),
                    posting.getSourceType(), posting.getSourceId(), posting.getIdempotencyKey(),
                    posting.getFailReason(), posting.getRetryCount(), posting.getStatus().name());
        }
    }
}
