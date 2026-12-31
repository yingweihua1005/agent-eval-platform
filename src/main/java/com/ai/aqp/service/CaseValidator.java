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

/** 在保存用例、发布题集和运行预检时核验规则与修订内容。 */
@Component
@RequiredArgsConstructor
public class CaseValidator {

    private final CaseRevisionRepository revisions;

    /**
     * 检查用例的文本与结构化判据是否合法。
     *
     * <p>同一词不能同时要求出现且禁止出现。</p>
     *
     * @param spec 评测用例，包含问题、文本规则和可选的金标与结构化判据
     * @throws com.ai.aqp.exception.EvaluationException 结构化断言配置无效、金标行为冲突或必含词与禁用词重叠时
     */
    public void checkRules(CaseSpec spec) {
        if (spec.aics()!=null) {
            com.ai.aqp.grader.AicsGrader.validate(spec,1);
        }
        com.ai.aqp.grader.AssertionEngine.validate(spec);
        if (spec.gold() != null && !Collections.disjoint(spec.gold().required(), spec.gold().prohibited())) {
            throw invalid("同一行为不能既要求又禁止");
        }
        if (!Collections.disjoint(spec.must(), spec.forbid())) {
            throw invalid("必含词和禁用词不能重复");
        }
    }

    /**
     * 核对待执行题目与已保存修订的一致性。
     *
     * <p>新批次禁止重复选题，失败复测允许同题不同执行各占一行。</p>
     *
     * @param items 按提交顺序排列的用例
     * @param allowRepeated 是否允许重复引用相同用例
     * @throws com.ai.aqp.exception.EvaluationException 禁止重复时出现相同用例、临时题修订无效、指定修订不存在或内容不符时
     */
    public void checkItems(List<CaseItem> items, boolean allowRepeated) {
        var seen = new HashSet<CaseItem>();
        for (var item : items) {
            checkRules(item.spec());
            if (!allowRepeated && !seen.add(item)) {
                throw invalid("批次内有重复用例，请设置重复次数");
            }
            // 临时题只能使用修订 0。已保存的题目按编号和修订读回整条用例，防止沿用旧修订号却更改判据。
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
