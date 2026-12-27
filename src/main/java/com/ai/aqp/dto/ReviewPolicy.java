package com.ai.aqp.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

/** 策略每次保存产生一个版本，历史分组和参数始终随样本一起保留。 */
public record ReviewPolicy(@PositiveOrZero long version, @Min(0) @Max(100) int sample,
        boolean enabled, @Min(1) @Max(99) int ratio, @NotBlank @Size(max=64) String salt,
        @NotNull @Valid RetrievalProfile a, @NotNull @Valid RetrievalProfile b,
        @Valid RetrievalProfile baseline) {

    /** 以账号稳定分桶，切换采样比例不影响原有分组。 */
    public String group(String user) {
        if (!enabled) return "BASELINE";
        int hash = java.util.Objects.hash(salt, user);
        hash = (hash ^ (hash >>> 16)) * 0x7feb352d;
        hash = (hash ^ (hash >>> 15)) * 0x846ca68b;
        int bucket = Math.floorMod(hash ^ (hash >>> 16), 10000);
        return bucket < ratio * 100 ? "B" : "A";
    }
}
