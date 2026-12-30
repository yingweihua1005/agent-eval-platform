package com.ai.aqp.grader;

import com.ai.aqp.dto.AgentTrace;
import com.ai.aqp.dto.CaseSpec;
import com.ai.aqp.dto.RuleCheck;
import com.ai.aqp.dto.TrialResult;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 检查最终答复是否满足必含、禁用及扩展文本规则，并生成逐项判定。
 *
 * <p>确定性文本判分器，只对会话已核实的最终回答执行检查。</p>
 */
@Component
public class AnswerTextGrader {

    /** 语义发生变化必须升级版本，避免旧队列被新规则消费。 */
    public static final String VERSION = "answer-text-v3";

    /**
     * 按用例文本规则检查回答。
     *
     * <p>必含词和禁用词分别按输入顺序输出证据，空规则不计为通过。</p>
     *
     * @param spec 评测用例，包含问题、文本规则和可选的金标与结构化判据
     * @param answer 本轮生成的回答正文
     * @param trace 本次问答的会话标识及执行证据
     * @return 含逐条命中情况和文本结论的试次结果
     */
    public TrialResult grade(CaseSpec spec, String answer, AgentTrace trace) {
        if (answer == null || answer.isBlank()) {
            return TrialResult.error("未收到有效回答", trace);
        }
        var checks = new ArrayList<RuleCheck>();
        for (boolean required : List.of(true, false)) {
            for (String word : required ? spec.must() : spec.forbid()) {
                int pos = answer.indexOf(word);
                checks.add(new RuleCheck(word, required, required == (pos >= 0), pos));
            }
        }
        // 旧版必含词和禁用词逐项生效。扩展规则的 ANY 只在本组 MUST 内生效，不能抵销旧规则失败。
        boolean legacy=checks.stream().allMatch(RuleCheck::passed);
        if (spec.criteria()!=null) {
            var result=AssertionEngine.check(spec.criteria(),answer);
            checks.addAll(result.checks());
            if(!legacy || !result.passed())
                return new TrialResult("FAIL","未满足硬性断言",answer,trace,List.copyOf(checks));
            // 只有 BONUS 时不能靠加分项判通过。没有旧版文本规则就保留 UNKNOWN，交给后续分层判定。
            if(result.hasHard()) return new TrialResult("PASS","硬性断言已满足",answer,trace,List.copyOf(checks));
            if(spec.must().isEmpty() && spec.forbid().isEmpty())
                return new TrialResult("UNKNOWN","没有硬性文本判据",answer,trace,List.copyOf(checks));
        }
        if (checks.isEmpty()) {
            return new TrialResult("UNKNOWN", "未设置文本规则，需人工核实", answer, trace, List.of());
        }
        boolean passed = legacy;
        return new TrialResult(passed ? "PASS" : "FAIL", passed ? "文本规则全部通过" : "有未满足的文本规则",
                answer, trace, List.copyOf(checks));
    }
}
