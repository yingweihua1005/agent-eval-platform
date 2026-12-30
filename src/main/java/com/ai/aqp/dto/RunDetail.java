package com.ai.aqp.dto;

import java.util.List;

/**
 * 一个批次的完整执行详情。
 *
 * @param run 批次信息
 * @param trials 按执行位置排列的试次
 */
public record RunDetail(RunInfo run, List<TrialDetail> trials) {
}
