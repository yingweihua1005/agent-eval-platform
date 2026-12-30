package com.ai.aqp.dto;

/**
 * 最近运行列表中的批次摘要。
 *
 * <p>最近运行列表的轻量投影，created 使用 Unix 毫秒。</p>
 *
 * @param id 批次编号
 * @param status 执行状态
 * @param created 创建时间戳（毫秒）
 * @param build 被测构建标识
 * @param question 代表问题
 * @param total 试次总数
 */
public record RunSummary(String id, String status, long created, String build, String question, int total) {
}
