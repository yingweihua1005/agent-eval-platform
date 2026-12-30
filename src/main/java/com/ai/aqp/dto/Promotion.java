package com.ai.aqp.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.UUID;

/**
 * 将问题样本转入题库的请求。
 *
 * @param sourceId 样本或试次编号
 * @param origin 来源类别
 * @param cause 人工确认的根因
 * @param reason 确认理由
 * @param context 补充对话背景
 * @param precondition 重放时的业务条件
 * @param basis 标注依据，不发送给被测 Agent
 * @param gold 新题采用的金标
 */
public record Promotion(@NotNull UUID sourceId, @Pattern(regexp="online|trial") @NotNull String origin,
        @NotBlank @Pattern(regexp="INTENT|RETRIEVAL|UNSUPPORTED|BEHAVIOR|POLICY|TOOL|SLOW|OTHER") String cause,
        @NotBlank @Size(max=1000) String reason, @NotNull @Valid GoldStandard gold,
        @Size(max=1500) String context,@Size(max=500) String precondition,@Size(max=512) String basis) {
}
