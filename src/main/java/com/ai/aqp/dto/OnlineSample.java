package com.ai.aqp.dto;

/**
 * 在线质检从 ReviewChannel.exchange 拉取的已完成轮次。turnId 用于去重，sequence 随反馈更新。
 * retrieved 表示发起过检索，允许无命中。只有 sampled 为真才传输问答、知识正文和工具摘要。
 * rating 和 resolved 为空表示尚无用户反馈，统计时不计入对应分母。
 */
public record OnlineSample(long sequence, String turnId, int attempt, String sessionId, long version,
        String arm, boolean retrieved, long elapsed, boolean sampled, String question, String answer,
        String evidence, Integer rating, Boolean resolved, String tools) {
}
