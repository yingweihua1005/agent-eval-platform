package com.ai.aqp.dto;

import jakarta.validation.constraints.*;
import java.util.List;

/** 人工确认的语义标准。行为要求按整条判断，与字面关键词分开。 */
public record GoldStandard(@NotBlank @Size(max=80) String category,
        @NotEmpty @Size(max=16) List<@NotBlank @Size(max=500) String> required,
        @NotNull @Size(max=16) List<@NotBlank @Size(max=500) String> prohibited,
        boolean requireEvidence,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        @Size(max=16) List<@NotNull @Min(1) @Max(10000) Integer> weights) {
    /** 未指定权重时各必答要点等权。 */
    public GoldStandard(String category,List<String> required,List<String> prohibited,boolean requireEvidence) {
        this(category,required,prohibited,requireEvidence,null);
    }

    /** 校验权重与必答项按位置一一对应。 */
    @AssertTrue(message="权重数应和必须行为数一致")
    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean isAligned() {
        return weights==null || required!=null && weights.size()==required.size();
    }

    /** 要点覆盖与硬判据分开，低权重要点遗漏仍会触发原规则失败。 */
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
