package com.ai.aqp.client;

import com.ai.aqp.dto.AgentTrace;

/**
 * 客服端 SSE 的最终回答和本次执行的核对结果。
 * @param answer 取自 done 终帧的完整回答，传输失败时为空
 * @param trace 由 start 帧定位的执行尝试，来源与制品可信度另行核验
 * @param error 传输或协议故障说明，正常响应为空
 * @param verified 靶场历史中的问题、回答和执行标识是否与本次响应一致
 * @param evidence done 帧中本轮接纳的知识原文，缺失时为空串，按原文验签并提交裁判
 */
public record AgentReply(String answer, AgentTrace trace, String error, boolean verified, String evidence) {

    /** 兼容无知识正文的响应，以空串表示本次没有可供裁判核对的资料。 */
    public AgentReply(String answer, AgentTrace trace, String error, boolean verified) {
        this(answer, trace, error, verified, "");
    }

    /** 协议或网络错误保留已取得的诊断定位信息。 */
    static AgentReply error(String reason, AgentTrace trace) {
        return new AgentReply(null, trace, reason, false);
    }
}
