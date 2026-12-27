package com.ai.aqp.dto;

/** 预检结果，total 为展开重复次数后的执行总数。 */
public record RunPreview(RunPlan plan, String planDigest, int total) {
}
