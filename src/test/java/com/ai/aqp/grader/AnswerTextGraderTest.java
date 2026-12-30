package com.ai.aqp.grader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ai.aqp.dto.CaseSpec;
import com.ai.aqp.dto.RuleCheck;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 验证回答中的必含、禁用及其他文本规则如何影响结论。
 *
 * <p>通过率只包含具备明确文本判定的执行。</p>
 */
class AnswerTextGraderTest {

    private final AnswerTextGrader grader = new AnswerTextGrader();
    private final CaseSpec spec = new CaseSpec("查订单", List.of("订单"), List.of("撤销"));

    /** 仅用最终回答匹配文本规则并记录实际位置。 */
    @Test
    void checksUseActualAnswer() {
        var mismatch = grader.grade(spec, "工单已撤销", null);
        assertEquals("FAIL", mismatch.verdict());
        assertTrue(mismatch.checks().stream().noneMatch(RuleCheck::passed));
        var pass = grader.grade(spec, "查订单", null);
        assertEquals("PASS", pass.verdict());
        assertEquals(1, pass.checks().getFirst().offset());
        assertEquals(-1, pass.checks().getLast().offset());
    }

    /** 验证有效回答缺少文本规则时返回 UNKNOWN，回答只有空白时返回 ERROR。 */
    @Test
    void noRulesOrBlankAnswerCannotPass() {
        var empty = new CaseSpec("查订单", List.of(), List.of());
        assertEquals("UNKNOWN", grader.grade(empty, "已撤销", null).verdict());
        assertEquals("ERROR", grader.grade(spec, "  ", null).verdict());
    }
}
