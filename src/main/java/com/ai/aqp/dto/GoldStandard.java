package com.ai.aqp.dto;

import jakarta.validation.constraints.*;
import java.util.List;

/**
 * 供模型裁判核对的人工金标。
 *
 * <p>人工确认的语义标准。行为要求按整条判断，与字面关键词分开。</p>
 *
 * @param category 预期问题类别
 * @param required 必须满足的行为
 * @param prohibited 禁止出现的行为
 * @param requireEvidence 是否要求知识证据
 * @param weights 必须行为的逐项权重，缺省时等权
 */
public record GoldStandard(@NotBlank @Size(max=80) String category,
        @NotEmpty @Size(max=16) List<@NotBlank @Size(max=500) String> required,
        @NotNull @Size(max=16) List<@NotBlank @Size(max=500) String> prohibited,
        boolean requireEvidence,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        @Size(max=16) List<@NotNull @Min(1) @Max(10000) Integer> weights) {
    /**
     * 构造供模型裁判核对的人工金标。
     *
     * <p>未指定权重时各必答要点等权。</p>
     *
     * @param category 预期问题类别
     * @param required 必须满足的行为
     * @param prohibited 禁止出现的行为
     * @param requireEvidence 是否要求知识证据
     */
    public GoldStandard(String category,List<String> required,List<String> prohibited,boolean requireEvidence) {
        this(category,required,prohibited,requireEvidence,null);
    }

    /**
     * 检查行为权重与必须行为是否一一对应。
     *
     * @return 未指定权重，或权重数量等于必须行为数量时返回 true
     */
    @AssertTrue(message="权重数应和必须行为数一致")
    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean isAligned() {
        return weights==null || required!=null && weights.size()==required.size();
    }

    /**
     * 计算必须行为的加权满足比例。
     *
     * <p>要点覆盖与硬判据分开，低权重要点遗漏仍会触发原规则失败。</p>
     *
     * @param checks 逐项对应全部必须行为的非空通过标志列表，顺序与金标一致
     * @return 必须行为的加权满足比例
     */
    public double coverage(List<Boolean> checks) {
        int n=0,d=0;
        for(int i=0;i<checks.size();i++) {
            int w=weights==null?1:weights.get(i);
            d+=w;
            if(checks.get(i)) n+=w;
        }
        return n/(double)d;
    }
}
