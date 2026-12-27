package com.ai.aqp.dto;

import java.util.List;
import java.util.Map;

/** 三层判定与可复算的原始测量值，未声明的层标为 NA，缺少证据标为 UNKNOWN。 */
public record Assessment(String text,String answer,String process,String business,List<String> reasons,
                         Map<String,Value> observations) {
    /** 数值以原始分子分母持久化。按题平均的指标将单题值作为分子，分母为一。 */
    public record Value(double numerator,double denominator) {}
}
