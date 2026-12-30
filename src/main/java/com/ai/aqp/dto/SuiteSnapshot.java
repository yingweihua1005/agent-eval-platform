package com.ai.aqp.dto;

import java.util.List;

/**
 * 发布时固化的题集。
 *
 * @param id 题集快照编号
 * @param title 题集名称
 * @param items 按发布顺序保存的用例
 */
public record SuiteSnapshot(String id, String title, List<CaseItem> items) {
}
