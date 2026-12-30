package com.ai.aqp.dto;

/**
 * 一次评测试次的执行详情。
 *
 * <p>报告与证据面板共用的执行详情，执行未结束时没有结果。</p>
 *
 * @param id 试次编号
 * @param position 批次中的位置
 * @param item 该次执行的用例
 * @param status 执行状态
 * @param elapsedMs 平台耗时（毫秒）
 * @param result 判分结果，未完成时可空
 */
public record TrialDetail(String id, int position, CaseItem item, String status, Long elapsedMs, TrialResult result) {
}
