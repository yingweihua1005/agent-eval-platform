package com.ai.aqp.dto;

/**
 * 供在线质检和反馈分析使用的问答样本。
 *
 * <p>在线质检从 ReviewChannel.exchange 拉取的已完成轮次。turnId 用于去重，sequence 随反馈更新。
 * retrieved 表示发起过检索，允许无命中。只有 sampled 为真才传输问答、知识正文和工具摘要。
 * rating 和 resolved 为空表示尚无用户反馈，统计时不计入对应分母。</p>
 *
 * @param sequence 增量同步序号
 * @param turnId 轮次编号
 * @param attempt 尝试序号
 * @param sessionId 会话编号
 * @param version 策略版本
 * @param arm 实验分组
 * @param retrieved 是否发起过检索
 * @param elapsed 执行耗时（毫秒）
 * @param sampled 是否抽中质检
 * @param question 原始问题
 * @param answer 实际回答
 * @param evidence 采纳的知识证据
 * @param rating 用户评分
 * @param resolved 用户反馈的解决状态
 * @param samplingVersion 抽样策略版本
 * @param rule 入样规则名
 * @param outcome 终态或异常码
 * @param occurredMs 原始发生时间，毫秒
 * @param tools 工具调用摘要
 */
public record OnlineSample(long sequence, String turnId, int attempt, String sessionId, long version,
        String arm, boolean retrieved, long elapsed, boolean sampled, String question, String answer,
        String evidence, Integer rating, Boolean resolved, String tools,long samplingVersion,String rule,String outcome,long occurredMs) {
}
