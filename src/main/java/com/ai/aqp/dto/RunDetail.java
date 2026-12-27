package com.ai.aqp.dto;

import java.util.List;

/** 同一数据库快照内读取的批次及有序执行明细。 */
public record RunDetail(RunInfo run, List<TrialDetail> trials) {
}
