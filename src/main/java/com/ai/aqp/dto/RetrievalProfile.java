package com.ai.aqp.dto;

import jakarta.validation.constraints.*;

/** 只允许覆盖检索策略，不允许下发地址、租户和凭证。 */
public record RetrievalProfile(
        @Min(1) @Max(50) int topK, @Min(1) @Max(100) int candidates,
        boolean hybrid, boolean rerankerEnabled,
        @DecimalMin("0") @DecimalMax("1") double minScore,
        @DecimalMin("0") @DecimalMax("1") double relativeScoreRatio,
        @DecimalMin("0") @DecimalMax("1000") double coarseMinScore) {

    /** 保证候选数足够且阈值有限，避免异常浮点数进入检索参数。 */
    public RetrievalProfile {
        if (candidates < topK || !Double.isFinite(minScore) || !Double.isFinite(relativeScoreRatio)
                || !Double.isFinite(coarseMinScore)) throw new IllegalArgumentException("检索策略无效");
    }
}
