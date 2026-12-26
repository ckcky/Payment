package com.payment.payment.api.dto;

import com.payment.common.core.error.BizException;
import com.payment.common.core.error.ErrorCodes;
import com.payment.common.dto.channel.ChannelPayStatus;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * 未知支付收敛请求：携带权威结果（SUCCESS / FAILURE）。
 */
public record ResolveRequest(
        @NotNull @Pattern(regexp = "SUCCESS|FAILURE", message = "result must be SUCCESS or FAILURE")
        String result,
        String channelReference,
        String reason) {

    /**
     * 权威结论 → 跨域三档口径（spec 041 / T17）：接入层只说 common-dto，
     * 不再产出渠道域内部件 {@code ChannelResult}（ADR-0084 plan §2）。
     */
    public ChannelPayStatus toStatus() {
        return switch (result) {
            case "SUCCESS" -> ChannelPayStatus.SUCCESS;
            case "FAILURE" -> ChannelPayStatus.FAILURE;
            default -> throw BizException.of(ErrorCodes.INVALID_ARGUMENT, "invalid result: " + result);
        };
    }
}
