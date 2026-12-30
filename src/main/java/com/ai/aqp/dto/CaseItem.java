package com.ai.aqp.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

/**
 * 一道评测题的指定修订及内容。
 *
 * <p>题目引用与内容快照，临时题使用空编号和修订号 0。</p>
 *
 * @param caseId 用例编号，临时题为空
 * @param revision 修订序号，临时题为零
 * @param spec 该修订的提问与判据
 */
public record CaseItem(UUID caseId, @Min(0) int revision, @Valid @NotNull CaseSpec spec) {
}
