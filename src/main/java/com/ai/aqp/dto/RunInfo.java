package com.ai.aqp.dto;

/**
 * 批次详情中的计划与状态。
 *
 * @param id 批次编号
 * @param created 创建时间
 * @param status 当前状态
 * @param plan 冻结的执行计划
 * @param digest 计划摘要
 */
public record RunInfo(String id, String created, String status, RunPlan plan, String digest) {
}
