package com.ai.aqp.service;

import static com.ai.aqp.exception.EvaluationException.conflict;
import static com.ai.aqp.exception.EvaluationException.invalid;

import com.ai.aqp.dto.CaseItem;
import com.ai.aqp.dto.CaseSpec;
import com.ai.aqp.exception.EvaluationException;
import com.ai.aqp.repository.CaseRevisionRepository;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 保存、固定题集与预检共用的题目校验规则。 */
@Component
@RequiredArgsConstructor
public class CaseValidator {

    private final CaseRevisionRepository revisions;

    /** 同一词不能同时要求出现且禁止出现。 */
    public void checkRules(CaseSpec spec) {
        com.ai.aqp.grader.AssertionEngine.validate(spec);
        if (spec.gold() != null && !Collections.disjoint(spec.gold().required(), spec.gold().prohibited())) {
            throw invalid("同一行为不能既要求又禁止");
        }
        if (!Collections.disjoint(spec.must(), spec.forbid())) {
            throw invalid("必含词和禁用词不能重复");
        }
    }

    /** 新批次禁止重复选题，失败复测允许同题不同执行各占一行。 */
    public void checkItems(List<CaseItem> items, boolean allowRepeated) {
        var seen = new HashSet<CaseItem>();
        for (var item : items) {
            checkRules(item.spec());
            if (!allowRepeated && !seen.add(item)) {
                throw invalid("批次内有重复用例，请设置重复次数");
            }
            if (item.caseId() == null) {
                if (item.revision() != 0) {
                    throw invalid("临时题修订错误");
                }
            } else if (!revisions.find(item.caseId(), item.revision())
                    .orElseThrow(EvaluationException::missing).equals(item)) {
                throw conflict("内容不匹配该题修订，请刷新题库");
            }
        }
    }
}
