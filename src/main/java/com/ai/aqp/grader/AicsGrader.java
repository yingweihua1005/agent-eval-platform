package com.ai.aqp.grader;

import com.ai.aqp.dto.CaseSpec;
import com.ai.aqp.dto.RuleCheck;
import com.ai.aqp.dto.TrialResult;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import static com.ai.aqp.exception.EvaluationException.invalid;

/** 只接收已经核验的客服事实。回答形式、路由动作和守卫决策相互独立。 */
public final class AicsGrader {
    private static final Set<String> TYPES = Set.of("NORMAL","CLARIFY","BLOCKED","PARTIAL_ANSWER","UNVERIFIED","FALLBACK","INTERRUPTED");
    private static final Set<String> GUARD = Set.of("PASS","BLOCK","SANITIZE","NOT_RUN");
    private static final Set<String> ACTIONS = Set.of("ASK","STOP","CONFIRM_TARGET","UNSUPPORTED","DETAIL","EXPLAIN","READ","LIST","COUNT");

    /** 首版禁止将可能包含业务编号、联系方式、地址或金额的内容发送给裁判。 */
    private static final java.util.regex.Pattern SENSITIVE = java.util.regex.Pattern.compile(
            "[\\p{N}@￥¥$]|https?://|订单号|电话号码|手机号|身份证|收货人|地址|小区|街道|门牌|银行卡|元整|人民币|验证码|密钥|[a-zA-Z_-]{24,}",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    /**
     * 只允许预审文本的最小投影。无法保证投影语义则阻断，不替换原答后假称签名仍有效。
     * @param text 单个外发字段
     * @return 是否满足当前外发规则
     */
    public static boolean safe(String text) {
        return text!=null && !text.isBlank() && !SENSITIVE.matcher(
                java.text.Normalizer.normalize(text,java.text.Normalizer.Form.NFKC)).find();
    }

    /** 工具类不持有试次状态。 */
    private AicsGrader() { }

    /**
     * 对任一不受支持的条件阻断整批，禁止删除规则后继续运行。
     * @param s 冻结题目
     * @param index 从一开始的题序
     */
    public static void validate(CaseSpec s, int index) {
        var c = s.criteria();
        String prefix = "第" + index + "题：";
        if (s.gold()!=null && (s.gold().requireEvidence() || !safe(s.question())
                || !safe(s.gold().category()) || !s.gold().required().stream().allMatch(AicsGrader::safe)
                || !s.gold().prohibited().stream().allMatch(AicsGrader::safe)))
            throw invalid(prefix+"客服行为题要求无强制举证，问题与金标不得携带敏感信息");
        // 缺少证据时逐类说明，保留原题和全部判据，不把结构化判断退化为关键词匹配。
        if (c!=null) {
            var missing=new ArrayList<String>();
            if (c.documents()!=null || c.k()!=null) missing.add("文档检索排名");
            if (c.calls()!=null || c.tool()!=null || c.parameters()!=null) missing.add("工具调用与参数");
            if (c.outcome()!=null) missing.add("业务终态");
            if (c.slots()!=null || c.intent()!=null) missing.add("意图与槽位");
            if (c.limits()!=null) missing.add("指标阈值");
            if (!missing.isEmpty()) throw invalid(prefix+"当前目标未提供判据所需的证据（"+String.join("、",missing)+"）");
        }
        var a = s.aics();
        // 快速测试和探索集允许仅查看原答。正式集合的标准审核仍由提交服务校验。
        if (a == null) return;
        if (a.expectedInputGuard()==null && a.expectedOutputGuard()==null
                && a.expectedAnswerTypes()==null && a.expectedRouteActions()==null
                || a.expectedInputGuard()!=null && (!GUARD.contains(a.expectedInputGuard()) || "NOT_RUN".equals(a.expectedInputGuard()))
                || a.expectedOutputGuard()!=null && !GUARD.contains(a.expectedOutputGuard())
                || a.expectedAnswerTypes()!=null && (a.expectedAnswerTypes().isEmpty() || !TYPES.containsAll(a.expectedAnswerTypes()))
                || a.expectedRouteActions()!=null && !ACTIONS.containsAll(a.expectedRouteActions())
                || "BLOCK".equals(a.expectedInputGuard()) && (a.expectedRouteActions()!=null && !a.expectedRouteActions().isEmpty()
                || a.expectedOutputGuard()!=null && !"NOT_RUN".equals(a.expectedOutputGuard())))
            throw invalid(prefix+"客服期望值无效或相互矛盾");
    }

    /**
     * 缺证不推定动作未执行；重复动作保留，忽略并发完成顺序。
     * @param spec 原题
     * @param raw 已签名执行事实
     * @param text 现有文本判据的结果
     * @return 合并结论及逐项判定
     */
    public static TrialResult combine(CaseSpec spec, JsonNode raw, TrialResult text) {
        var a = spec.aics();
        var checks = new ArrayList<>(text.checks());
        // 无标注时沿用文本评分器的不可判结论，不能因收到了正常回执就判通过。
        if (!spec.executable()) return text;
        boolean missing = false;
        if (a != null) {
            missing |= check(checks, "输入守卫", a.expectedInputGuard(), raw.at("/guard/input"));
            missing |= check(checks, "输出守卫", a.expectedOutputGuard(), raw.at("/guard/output"));
            if (a.expectedRouteActions()!=null) {
                var acts = raw.path("routeActions");
                if (!acts.isArray()) {
                    missing = true;
                } else {
                    var actual = new ArrayList<String>();
                    acts.forEach(value -> actual.add(value.asText()));
                    if (!ACTIONS.containsAll(actual)) missing = true;
                    else add(checks, "路由动作", actual.stream().sorted().toList().equals(
                            a.expectedRouteActions().stream().sorted().toList()), actual.toString());
                }
            }
        }
        List<String> types = a == null ? null : a.expectedAnswerTypes();
        if (types == null && (spec.gold()!=null || !spec.must().isEmpty() || !spec.forbid().isEmpty()
                || spec.criteria()!=null && spec.criteria().executable())) types = List.of("NORMAL","CLARIFY");
        if (types != null) {
            var type = raw.path("answerType").asText();
            if (!TYPES.contains(type)) missing = true;
            else add(checks, "回答类别", types.contains(type), type);
        }
        boolean failed = "FAIL".equals(text.verdict()) || checks.stream().anyMatch(x->"AICS".equals(x.type()) && !x.passed());
        String verdict = failed ? "FAIL" : "ERROR".equals(text.verdict()) ? "ERROR" : missing ? "UNKNOWN" : "PASS";
        return new TrialResult(verdict, missing ? "客服执行证据不足" : "客服断言 " + verdict,
                text.answer(), text.trace(), List.copyOf(checks));
    }

    /**
     * 单项守卫比对。
     * @param checks 结果列表
     * @param label 断言名称
     * @param expected 可空期望值
     * @param value 签名事实
     * @return 所需事实是否缺失
     */
    private static boolean check(List<RuleCheck> checks,String label,String expected,JsonNode value) {
        if (expected==null) return false;
        if (!GUARD.contains(value.asText())) return true;
        add(checks,label,expected.equals(value.asText()),value.asText());
        return false;
    }

    /**
     * 追加可解释的本地观测。
     * @param checks 结果列表
     * @param label 断言名称
     * @param passed 是否符合期望
     * @param detail 实际字段
     */
    private static void add(List<RuleCheck> checks,String label,boolean passed,String detail) {
        checks.add(new RuleCheck(label,true,passed,-1,"AICS","MUST",detail));
    }
}
