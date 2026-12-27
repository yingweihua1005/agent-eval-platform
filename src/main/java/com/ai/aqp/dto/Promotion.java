package com.ai.aqp.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.UUID;

/** 转正前由人工核对根因和期望行为，来源问题由服务器读取。 */
public record Promotion(@NotNull UUID sourceId, @Pattern(regexp="online|trial") @NotNull String origin,
        @NotBlank @Pattern(regexp="INTENT|RETRIEVAL|UNSUPPORTED|BEHAVIOR|POLICY|TOOL|SLOW|OTHER") String cause,
        @NotBlank @Size(max=1000) String reason, @NotNull @Valid GoldStandard gold) {
}
