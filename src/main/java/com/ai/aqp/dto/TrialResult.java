package com.ai.aqp.dto;

import java.util.List;

/**
 * 一次问答的判分结论与证据。
 *
 * <p>单次评测结论，执行错误与文本断言失败分开记录。</p>
 *
 * @param verdict 最终结论
 * @param reason 判定原因
 * @param answer 原始回答
 * @param trace 执行追踪信息
 * @param checks 文本检查明细
 * @param review 模型裁判记录
 * @param assessment 分层评估结果
 */
public record TrialResult(String verdict, String reason, String answer, AgentTrace trace, List<RuleCheck> checks,
                          @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Review review,
                          @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                          Assessment assessment) {
    /**
     * 构造一次问答的判分结论与证据。
     *
     * <p>原始文本和裁判输出还未合并过程判据，旧记录也没有分层判定。</p>
     *
     * @param verdict 最终结论
     * @param reason 判定原因
     * @param answer 原始回答
     * @param trace 执行追踪信息
     * @param checks 文本检查明细
     * @param review 模型裁判记录
     */
    public TrialResult(String verdict,String reason,String answer,AgentTrace trace,List<RuleCheck> checks,Review review) {
        this(verdict,reason,answer,trace,checks,review,null);
    }

    /**
     * 为纯文本规则或无法判分的试次生成不含模型评审的结果。
     *
     * @param verdict 最终结论
     * @param reason 判定原因
     * @param answer 原始回答
     * @param trace 执行追踪信息
     * @param checks 文本检查明细
     */
    public TrialResult(String verdict, String reason, String answer, AgentTrace trace, List<RuleCheck> checks) {
        this(verdict, reason, answer, trace, checks, null);
    }

    /**
     * 将执行异常封装为附带原因和可用轨迹的错误结果。
     *
     * <p>执行失败时不伪造答案，也不生成文本断言。</p>
     *
     * @param reason 本次判定或失败的原因
     * @param trace 本次问答的会话标识及执行证据
     * @return 附带原因和可用轨迹的错误结果
     */
    public static TrialResult error(String reason, AgentTrace trace) {
        return new TrialResult("ERROR", reason, null, trace, List.of());
    }
}
