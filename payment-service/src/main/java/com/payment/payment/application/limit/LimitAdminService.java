package com.payment.payment.application.limit;

import com.payment.payment.domain.UserPaymentLimit;
import com.payment.payment.domain.UserPaymentLimitRepository;
import org.springframework.stereotype.Service;

/**
 * 限额配置写入口（spec 027 / FR-020 / FR-025；spec 041 / T19 从 {@code LimitController}
 * 抽到应用层）。
 *
 * <h3>为什么必须抽出来</h3>
 * <p>改造前 {@code LimitController} 直接持有 {@code UserPaymentLimitRepository} 并自己
 * {@code upsert} / {@code delete}——违反 FR-009 / SC-009 与四层单向依赖。写入口归应用层后，
 * Controller 只剩「校验入参 → 调一个方法 → 出 JSON」。</p>
 *
 * <p><b>写操作的性质</b>（D9）：改的是<b>限额配置</b>，不产生任何资金动作——这与
 * ADR-0048「禁止演示页伪造业务事实」是两回事，故演示组件对其开放同源代理，并在 ADR-0071
 * 登记为 ADR-0048 的显式例外（例外范围<b>仅限</b> {@code /internal/limits/**}）。</p>
 */
@Service
public class LimitAdminService {

    private final UserPaymentLimitRepository limitRepository;

    public LimitAdminService(UserPaymentLimitRepository limitRepository) {
        this.limitRepository = limitRepository;
    }

    /**
     * 幂等 upsert 限额配置（FR-020）。三个额度 0 = 该周期不限。
     *
     * <p>用户与币种的有效性由调用方先经 {@link LimitReserveService#requireUserAndCurrency}
     * 校验（与读路径同一口径）；本方法只负责落库语义。</p>
     */
    public UserPaymentLimit setLimit(String userId, String currencyCode,
                                     long dailyLimitMinor, long monthlyLimitMinor,
                                     long yearlyLimitMinor, String status) {
        return limitRepository.upsert(new UserPaymentLimit(null, userId, currencyCode,
                dailyLimitMinor, monthlyLimitMinor, yearlyLimitMinor,
                status == null || status.isBlank() ? UserPaymentLimit.STATUS_ACTIVE : status,
                null));
    }

    /**
     * 删除限额配置（FR-025：演示脚本清理用）。
     *
     * <p>语义是「回归不限额」——删掉配置行后 {@code isLimited()} 恒 false，
     * 用户行为与引入限额之前逐字节一致（SC-010）。</p>
     *
     * @return {@code true} = 确有行被删除
     */
    public boolean removeLimit(String userId, String currencyCode) {
        return limitRepository.delete(userId, currencyCode);
    }
}
