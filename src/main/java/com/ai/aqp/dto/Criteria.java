package com.ai.aqp.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.*;

/** 人工声明的判定契约，跟随用例修订冻结。空字段表示该项不参与判定，不能从回答反推期望。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Criteria(
        @NotNull @Pattern(regexp="ALL|ANY") String mode,
        @NotNull @Size(max=20) List<@NotNull @Valid Rule> rules,
        @Size(max=50) Map<@NotBlank @Size(max=160) String,@NotNull @Min(1) @Max(4) Integer> documents,
        @Min(1) @Max(50) Integer k,
        @Size(max=128) @Pattern(regexp="[a-zA-Z0-9_.-]+") String tool,
        @Size(max=20) Map<@NotBlank @Size(max=64) String,@NotNull @Size(max=150) String> parameters,
        @Size(max=160) String outcome,
        @Size(max=20) Map<@NotBlank @Size(max=64) String,@NotNull @Size(max=150) String> slots,
        @Size(max=64) String intent,
        @Size(max=21) Map<@Pattern(regexp="M(0[1-9]|1[0-9]|2[01])") String,@NotNull @DecimalMin("0") BigDecimal> limits) {
    /** 数值范围使用同单位闭区间，value 存单位。禁用规则始终独立，参考项不抵消硬性失败。 */
    public record Rule(@NotNull @Pattern(regexp="EXACT|NORMALIZED|REGEX|RANGE") String type,
            @NotNull @Pattern(regexp="MUST|BAN|BONUS") String role,
            @NotBlank @Size(max=160) String value,
            @Digits(integer=16,fraction=6) BigDecimal min,@Digits(integer=16,fraction=6) BigDecimal max,
            @Size(max=60) String anchor) {}

    /** 只有可产生独立结论的条件才允许作为唯一送审依据。 */
    public boolean executable() {
        return rules.stream().anyMatch(x->!"BONUS".equals(x.role())) || tool!=null || documents!=null
                || outcome!=null || slots!=null || intent!=null;
    }
}
