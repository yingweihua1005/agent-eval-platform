package com.ai.aqp.dto;

/** 最近运行列表的轻量投影，created 使用 Unix 毫秒。 */
public record RunSummary(String id, String status, long created, String build, String question, int total) {
}
