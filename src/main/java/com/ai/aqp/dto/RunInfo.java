package com.ai.aqp.dto;

/** 批次详情头，created 保持 ISO UTC 字符串格式。 */
public record RunInfo(String id, String created, String status, RunPlan plan, String digest) {
}
