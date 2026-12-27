package com.ai.aqp.dto;

import java.util.List;

/** 单次评测结论，执行错误与文本断言失败分开记录。 */
public record TrialResult(String verdict, String reason, String answer, AgentTrace trace, List<RuleCheck> checks,
                          @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Review review,
                          @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                          Assessment assessment) {
    /** 原始文本和裁判输出还未合并过程判据，旧记录也没有分层判定。 */
    public TrialResult(String verdict,String reason,String answer,AgentTrace trace,List<RuleCheck> checks,Review review) {
        this(verdict,reason,answer,trace,checks,review,null);
    }

    /** 为纯文本规则或无法判分的试次生成不含模型评审的结果。 */
    public TrialResult(String verdict, String reason, String answer, AgentTrace trace, List<RuleCheck> checks) {
        this(verdict, reason, answer, trace, checks, null);
    }

    /** 执行失败时不伪造答案，也不生成文本断言。 */
    public static TrialResult error(String reason, AgentTrace trace) {
        return new TrialResult("ERROR", reason, null, trace, List.of());
    }
}
