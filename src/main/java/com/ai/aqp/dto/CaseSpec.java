package com.ai.aqp.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/** 问题及文本规则，只有 question 可以发往 Agent。 */
public record CaseSpec(
        @NotBlank @Size(max = 8000) String question,
        @NotNull @Size(max = 24) List<@NotBlank @Size(max = 200) String> must,
        @NotNull @Size(max = 24) List<@NotBlank @Size(max = 200) String> forbid,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        @jakarta.validation.Valid GoldStandard gold,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        @jakarta.validation.Valid CaseContext context,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        @jakarta.validation.Valid Criteria criteria) {

    /** 历史修订一律保持原有的逐字语义。 */
    public CaseSpec(String question,List<String> must,List<String> forbid,GoldStandard gold,CaseContext context) {
        this(question,must,forbid,gold,context,null);
    }

    /** 统一用例保存、送审及冻结时的可执行判据检查。 */
    public boolean executable() {
        return gold!=null || !must.isEmpty() || !forbid.isEmpty() || criteria!=null && criteria.executable();
    }

    /** 兼容未记录上下文的金标快照，缺省字段不参与序列化。 */
    public CaseSpec(String question, List<String> must, List<String> forbid, GoldStandard gold) {
        this(question, must, forbid, gold, null);
    }

    /** 创建只含文本规则的用例，不触发金标判分。 */
    public CaseSpec(String question, List<String> must, List<String> forbid) {
        this(question, must, forbid, null);
    }
}
