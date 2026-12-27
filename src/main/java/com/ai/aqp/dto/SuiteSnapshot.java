package com.ai.aqp.dto;

import java.util.List;

/** 与后续题目编辑隔离的题集快照。 */
public record SuiteSnapshot(String id, String title, List<CaseItem> items) {
}
