package com.ai.aqp.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

/** 题目引用与内容快照，临时题使用空编号和修订号 0。 */
public record CaseItem(UUID caseId, @Min(0) int revision, @Valid @NotNull CaseSpec spec) {
}
