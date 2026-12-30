package com.ai.aqp.dto;

/**
 * 提交批次前的执行预览。
 *
 * <p>预检结果，total 为展开重复次数后的执行总数。</p>
 *
 * @param plan 冻结计划
 * @param planDigest 供确认的计划摘要
 * @param total 展开重复后的试次总数
 */
public record RunPreview(RunPlan plan, String planDigest, int total) {
}
