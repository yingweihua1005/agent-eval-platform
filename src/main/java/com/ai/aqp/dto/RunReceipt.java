package com.ai.aqp.dto;

/**
 * 批次提交成功的回执。
 *
 * <p>同一提交意图重试成功时返回原批次编号。</p>
 *
 * @param runId 新建或幂等复用的批次编号
 */
public record RunReceipt(String runId) {
}
