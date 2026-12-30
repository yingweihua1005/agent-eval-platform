package com.ai.aqp.dto;

import jakarta.validation.constraints.*;

/**
 * 实验分组对应的知识检索参数。
 *
 * <p>只允许覆盖检索策略，不允许下发地址、租户和凭证。</p>
 *
 * @param topK 最多返回的结果数
 * @param candidates 初筛候选数
 * @param hybrid 是否混合检索
 * @param rerankerEnabled 是否启用重排
 * @param minScore 最低得分
 * @param relativeScoreRatio 相对最高分的保留比例
 * @param coarseMinScore 粗排最低分
 */
public record RetrievalProfile(
        @Min(1) @Max(50) int topK, @Min(1) @Max(100) int candidates,
        boolean hybrid, boolean rerankerEnabled,
        @DecimalMin("0") @DecimalMax("1") double minScore,
        @DecimalMin("0") @DecimalMax("1") double relativeScoreRatio,
        @DecimalMin("0") @DecimalMax("1000") double coarseMinScore) {

    /**
     * 校验并初始化实验分组对应的知识检索参数。
     *
     * <p>保证候选数足够且阈值有限，避免异常浮点数进入检索参数。</p>
     *
     * @param topK 最多返回的结果数
     * @param candidates 初筛候选数
     * @param hybrid 是否混合检索
     * @param rerankerEnabled 是否启用重排
     * @param minScore 最低得分
     * @param relativeScoreRatio 相对最高分的保留比例
     * @param coarseMinScore 粗排最低分
     */
    public RetrievalProfile {
        if (candidates < topK || !Double.isFinite(minScore) || !Double.isFinite(relativeScoreRatio)
                || !Double.isFinite(coarseMinScore)) throw new IllegalArgumentException("检索策略无效");
    }
}
