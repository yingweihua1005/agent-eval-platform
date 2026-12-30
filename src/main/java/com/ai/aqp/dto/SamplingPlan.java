package com.ai.aqp.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;

/**
 * 控制端发布、Agent 执行的显式授权名单与抽样规则。空名单关闭所有在线采集。
 * @param version 独立的抽样版本
 * @param accounts 授权 Agent 登录名，仅精确匹配
 * @param rules 按优先级由小到大匹配，首条命中后不降级套用其他比例
 */
public record SamplingPlan(@Min(0) long version,
        @NotNull @Size(max=500) List<@NotNull @Pattern(regexp="[a-z0-9_.-]{1,81}") String> accounts,
        @NotNull @Size(max=30) List<@Valid @NotNull Rule> rules){
    /**
     * 固定类型规则，不能上传可执行脚本。
     * @param name 策略名称，也用于同日去重计数
     * @param type 选取条件
     * @param percent 采样百分比
     * @param priority 优先序号
     * @param daily 每日最多采入量
     * @param slowMs 慢响应阈值，毫秒
     * @param enabled 是否启用
     * @param from 生效毫秒时间戳，零表示立即
     * @param until 停止毫秒时间戳，零表示无指定截止
     */
    public record Rule(@NotBlank @Size(max=60) String name,
            @NotNull @Pattern(regexp="NORMAL|REFUND|TOOL_ERROR|BAD|UNRESOLVED|SLOW|FAILED") String type,
            @Min(0) @Max(100) int percent,@Min(1) @Max(999) int priority,@Min(1) @Max(1000000) int daily,
            @Min(0) @Max(3600000) int slowMs,boolean enabled,@Min(0) long from,@Min(0) long until){}
}
