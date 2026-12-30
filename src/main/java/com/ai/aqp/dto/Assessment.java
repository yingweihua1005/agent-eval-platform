package com.ai.aqp.dto;

import java.util.List;
import java.util.Map;

/**
 * 试次的分层判分结果。
 *
 * <p>三层判定与可复算的原始测量值，未声明的层标为 NA，缺少证据标为 UNKNOWN。</p>
 *
 * @param text 文本规则结论
 * @param answer 回答质量结论
 * @param process 执行过程结论
 * @param business 业务结果结论
 * @param reasons 分层判定依据
 * @param observations 按指标保存的原始观测值
 */
public record Assessment(String text,String answer,String process,String business,List<String> reasons,
                         Map<String,Value> observations) {
    /**
     * 可用于跨试次聚合的指标分数。
     *
     * <p>数值以原始分子分母持久化。按题平均的指标将单题值作为分子，分母为一。</p>
     *
     * @param numerator 分子或单题测量值
     * @param denominator 分母或单题权重基数
     */
    public record Value(double numerator,double denominator) {}
}
