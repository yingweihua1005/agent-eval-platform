package com.ai.aqp.client;

import com.ai.aqp.dto.AgentTrace;

/**
 * Agent 问答响应与会话核验结果。
 *
 * @param answer 取自 done 终帧的完整回答，传输失败时为空
 * @param trace 由 start 帧定位的执行尝试，来源与制品可信度另行核验
 * @param error 传输或协议故障说明，正常响应为空
 * @param verified 靶场历史中的问题、回答和执行标识是否与本次响应一致
 * @param evidence done 帧中本轮接纳的知识原文，缺失时为空串，按原文验签并提交裁判
 */
public record AgentReply(String answer, AgentTrace trace, String error, boolean verified, String evidence) {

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
