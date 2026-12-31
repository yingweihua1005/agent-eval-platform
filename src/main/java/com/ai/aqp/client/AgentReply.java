package com.ai.aqp.client;

import com.ai.aqp.dto.AgentTrace;

/**
 * Agent 问答响应与会话核验结果。
 *
 * @param answer 取自 done 终帧的完整回答，传输失败时为空
 * @param trace 由 start 帧定位的执行尝试，来源与制品可信度另行核验
 * @param error 传输或协议故障说明，正常响应为空
 * @param verified 靶场历史中的问题、回答和执行标识是否与本次响应一致
 * @param aicsProof 客服平台签名信封，仅在受控执行日志中保存
 * @param evidence done 帧中本轮接纳的知识原文，缺失时为空串，按原文验签并提交裁判
 */
public record AgentReply(String answer, AgentTrace trace, String error, boolean verified, String evidence,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        com.fasterxml.jackson.databind.JsonNode aicsProof) {

    /**
     * 兼容旧协议，不合成客服签名。
     * @param answer 原始回答
     * @param trace 旧执行信息
     * @param error 失败原因
     * @param verified 原协议核验结果
     * @param evidence 可用知识证据
     */
    public AgentReply(String answer, AgentTrace trace, String error, boolean verified, String evidence) {
        this(answer, trace, error, verified, evidence, null);
    }

    /**
     * 构造 Agent 问答响应与会话核验结果。
     *
     * <p>兼容无知识正文的响应，以空串表示本次没有可供裁判核对的资料。</p>
     *
     * @param answer done帧中的完整回答
     * @param trace 本次尝试的追踪信息
     * @param error 传输或协议错误，正常时为空
     * @param verified 回答是否与会话历史一致
     */
    public AgentReply(String answer, AgentTrace trace, String error, boolean verified) {
        this(answer, trace, error, verified, "");
    }

    /**
     * 将请求失败信息封装为带错误原因的问答结果。
     *
     * <p>协议或网络错误保留已取得的诊断定位信息。</p>
     *
     * @param reason 本次判定或失败的原因
     * @param trace 本次问答的会话标识及执行证据
     * @return 带错误原因的问答结果
     */
    static AgentReply error(String reason, AgentTrace trace) {
        return new AgentReply(null, trace, reason, false);
    }
}
