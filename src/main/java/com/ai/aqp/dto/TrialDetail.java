package com.ai.aqp.dto;

/** 报告与证据面板共用的执行详情，执行未结束时没有结果。 */
public record TrialDetail(String id, int position, CaseItem item, String status, Long elapsedMs, TrialResult result) {
}
