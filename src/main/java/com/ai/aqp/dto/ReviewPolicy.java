package com.ai.aqp.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

/**
 * 在线检索基线和实验分组策略。
 *
 * <p>策略每次保存产生一个版本，历史分组和参数始终随样本一起保留。</p>
 *
 * @param version 策略版本
 * @param sample 历史单比例字段，新版本固定为零，抽检独立发布
 * @param enabled 是否启用分组实验
 * @param ratio B组所占百分比
 * @param salt 用于稳定分组的盐值
 * @param a A组检索参数
 * @param b B组检索参数
 * @param expiresAt 实验硬截止毫秒时间戳，空值禁止分流
 * @param baseline 基线检索参数，可空
 */
public record ReviewPolicy(@PositiveOrZero long version, @Min(0) @Max(100) int sample,
        boolean enabled, @Min(1) @Max(99) int ratio, @NotBlank @Size(max=64) String salt,
        @NotNull @Valid RetrievalProfile a, @NotNull @Valid RetrievalProfile b,
        @Valid RetrievalProfile baseline, Long expiresAt) {

    /**
     * 确定账号所属的检索实验分组。
     *
     * <p>以账号稳定分桶，切换采样比例不影响原有分组。</p>
     *
     * @param user 当前认证账号标识
     * @return 基线组或A、B实验组标识
     */
    public String group(String user) {
        if (!enabled || expiresAt==null || System.currentTimeMillis()>=expiresAt) return "BASELINE";
        // 与问答端使用相同的盐值和账号分配一万个桶，前 ratio% 分给 B 组，抽样比例不参与分组。
        int hash = java.util.Objects.hash(salt, user);
        hash = (hash ^ (hash >>> 16)) * 0x7feb352d;
        hash = (hash ^ (hash >>> 15)) * 0x846ca68b;
        int bucket = Math.floorMod(hash ^ (hash >>> 16), 10000);
        return bucket < ratio * 100 ? "B" : "A";
    }
}
