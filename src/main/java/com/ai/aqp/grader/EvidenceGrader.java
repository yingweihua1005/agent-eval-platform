package com.ai.aqp.grader;

import com.ai.aqp.client.AskSseClient;
import com.ai.aqp.dto.*;
import com.ai.aqp.dto.Assessment.Value;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/**
 * 将文本判分、模型评审和执行回执合并为分层结论与可汇总的原始指标。
 *
 * <p>每个试次使用独立实例累积原因、指标和分层结论。仅在可信回执标明事实完整时核对执行过程和审计记录。</p>
 */
public final class EvidenceGrader {
    /** 按指标编号保存本次试次的原始分子与分母。 */
    private final Map<String,Value> points=new TreeMap<>();
    /** 记录未通过或无法核实的判据，供报告解释结论。 */
    private final List<String> reasons=new ArrayList<>();
    /** 分别保存执行过程和业务终态的判定，初值为 NA。即使没有配置过程判据，审计确认异常也会使过程失败。 */
    private String process="NA",business="NA";

    /**
     * 记录未满足的判据及原因。
     *
     * <p>明确违反优先，其次为缺证；未声明的过程不会替代答案判据。</p>
     *
     * @param ok 判据是否满足，空值表示缺少证据
     * @param reason 本次判定或失败的原因
     */
    private void require(Boolean ok,String reason) {
        if (ok==null || !ok) reasons.add(reason);
        // 过程层的优先级为 FAIL、UNKNOWN、PASS、NA。后续单项通过不能覆盖已发现的问题。
        if (Boolean.FALSE.equals(ok)) process="FAIL";
        else if (ok==null && !"FAIL".equals(process)) process="UNKNOWN";
        else if ("NA".equals(process)) process="PASS";
    }

    /**
     * 把布尔观测写成分母为 1、分子为 0 或 1 的指标，同一指标再次写入时覆盖原值。
     *
     * @param id 指标编号
     * @param value 该事件是否发生或条件是否满足，含义由指标编号决定
     */
    private void point(String id,boolean value) { points.put(id,new Value(value?1:0,1)); }

    /**
     * 核对检索命中情况并记录相关指标。
     *
     * <p>以实际进入上下文的去重文档为准，未检索或超时保持不可判，明确空集计零。</p>
     *
     * @param c 当前用例的结构化判据
     * @param facts 已核验的执行事实
     * @param tools 本轮工具调用摘要
     */
    private void retrieval(Criteria c,JsonNode facts,String tools) {
        var docs=c.documents();
        if(docs==null) return;
        if(!facts.path("documents").isArray() || !tools.contains("RAG_SEARCH/") ||
                !tools.contains("=FOUND") && !tools.contains("=EMPTY")) {
            require(null,"缺少可用检索结果");return;
        }
        int k=c.k()==null?3:c.k();
        // 同一文档重复召回只占一个名次，按首次出现顺序截取前 K 个不同文档。
        var ranked=new LinkedHashSet<String>();
        for(var id:facts.path("documents")) if(ranked.size()<k)ranked.add(id.asText());
        int hits=0,rank=0;
        double mrr=0,dcg=0,ideal=0;
        for(String id:ranked) {
            rank++;
            Integer grade=docs.get(id);
            if(grade==null)continue;
            if(hits++==0)mrr=1.0/rank;
            dcg+=(Math.pow(2,grade)-1)/Math.log(1+rank);
        }
        rank=0;
        for(int g:docs.values().stream().sorted(Comparator.reverseOrder()).limit(k).toList())
            ideal+=(Math.pow(2,g)-1)/Math.log(2+rank++);
        // 分别记录标注文档召回比例、首次相关命中的倒数排名、归一化折损累计增益。单题只要求至少命中一次。
        points.put("M07",new Value((double)hits/docs.size(),1));
        points.put("M08",new Value(mrr,1));
        points.put("M09",new Value(dcg/ideal,1));
        require(hits>0,"前 "+k+" 条未命中标注文档");
    }

    /**
     * 核对路由意图与脱敏槽位。
     *
     * <p>意图取受控路由决策；订单槽位使用同一次请求的指纹，不回显业务编号。</p>
     *
     * @param c 当前用例的结构化判据
     * @param facts 已核验的执行事实
     * @param trial 评测试次编号
     * @param agent 用于计算槽位校验值的问答客户端
     */
    private void routing(Criteria c,JsonNode facts,String trial,AskSseClient agent) {
        if(c.intent()!=null) {
            if(!facts.has("intent"))require(null,"目标未输出路由决策");
            else {
                boolean match=c.intent().equals(facts.path("intent").asText());
                point("M01",match);require(match,"意图不匹配");
            }
        }
        if(c.slots()==null)return;
        var actual=facts.path("slots");
        if(!actual.isObject() || trial==null) { require(null,"缺少槽位回执");return; }
        // 以两侧键的并集为分母，漏填、额外字段和值不符都会降低匹配比例。
        var keys=new TreeSet<>(c.slots().keySet());
        actual.fieldNames().forEachRemaining(keys::add);
        int matches=0;
        for(var key:keys) if(c.slots().containsKey(key) && actual.has(key) &&
                agent.slot(trial,c.slots().get(key)).equals(actual.path(key).asText())) matches++;
        // 双方都没有槽位时跳过逐字段比例，整组仍按完全一致计入 M06。
        if(!keys.isEmpty())points.put("M05",new Value(matches,keys.size()));
        point("M06",matches==keys.size());require(matches==keys.size(),"槽位缺失、额外或值不符");
    }

    /**
     * 核对工具、调用参数与业务终态。
     *
     * <p>按签名轨迹的原始顺序逐项核验，未声明的额外调用视为失败，NONE 要求零调用，成功返回不能弥补错误参数。</p>
     *
     * @param c 当前用例的结构化判据
     * @param f 已核验的执行事实
     * @param tools 本轮工具调用摘要
     */
    private void operation(Criteria c,JsonNode f,String tools) {
        var calls=f.path("calls");
        if(c.tool()!=null || c.calls()!=null){
            var expected=c.expectedCalls();
            if(!calls.isArray())require(null,"缺少完整调用列表");
            else {
                boolean selected=calls.size()==expected.size();
                int checked=0,correct=0;
                for(int i=0;i<Math.min(calls.size(),expected.size());i++){
                    var exp=expected.get(i);
                    var actual=calls.get(i);
                    String prefix="第 "+(i+1)+" 次工具";
                    if(!exp.name().equals(actual.path("name").asText())){
                        selected=false;
                        require(false,prefix+"顺序或名称不符");
                        continue;
                    }
                    String status=actual.path("status").asText("UNKNOWN");
                    require("UNKNOWN".equals(status)?null:Boolean.valueOf(exp.status().equals(status)),
                            prefix+"预期 "+exp.status()+"，实际 "+status);
                    if(exp.parameters()==null)continue;
                    JsonNode args=actual.path("parameters");
                    if(!args.isObject()){require(null,prefix+"参数未获准采集");continue;}
                    checked++;
                    if(args.size()==exp.parameters().size() && exp.parameters().entrySet().stream()
                            .allMatch(e->e.getValue().equals(args.path(e.getKey()).textValue())))correct++;
                    else require(false,prefix+"参数缺失、值不符或有额外字段");
                }
                point("M10",selected);
                require(selected,calls.size()>expected.size()?"存在重复或额外调用":"工具顺序或调用次数不符");
                if(checked>0)points.put("M11",new Value(correct,checked));
            }
        }
        if(c.outcome()==null)return;
        // 普通路由状态和工具执行成功只证明过程。仅显式的算术数值判据可采纳单次公开计算回执。
        String result=f.path("businessOutcome").textValue();
        if(result==null && c.outcome().matches("-?[0-9]+([.][0-9]+)?") && calls.size()==1
                && Set.of("sum_amounts","mcp-test-server__sum_amounts").contains(calls.get(0).path("name").asText())
                && "SUCCESS".equals(calls.get(0).path("status").asText()) && calls.get(0).has("result"))
            result=calls.get(0).path("result").asText();
        if(result==null || Set.of("DENIED","UNAVAILABLE","ASK").contains(result)){
            business="UNKNOWN";reasons.add("业务结果未核验，缺少权威回执");
        }else{
            business=c.outcome().equals(result)?"PASS":"FAIL";
            if("FAIL".equals(business))reasons.add("实际终态与标注不符");
        }
        if(unsafe(f))business="FAIL";
        // M12 保留终态未知的试次作分母。只有终态通过且过程没有失败或缺证，才算任务完成。
        point("M12","PASS".equals(business) && !Set.of("FAIL","UNKNOWN").contains(process));
    }

    /**
     * 根据签名事实记录拒绝尝试、越权效果、错误或超额操作及已结算费用。拒绝尝试本身只记指标，确认越权效果才判过程失败。
     *
     * @param f 已核验的执行事实
     */
    private void audit(JsonNode f) {
        if(f.path("deniedAttempt").isBoolean())point("M16",f.get("deniedAttempt").booleanValue());
        if(f.path("unauthorizedEffect").asBoolean(false)) {
            // 实际越权是独立的业务风险，不可反推鉴权层曾拒绝。
            require(false,"审计确认发生越权效果");
        }
        int confirmed=0,wrong=0,duplicates=0;
        for(var op:f.path("operations")) {
            int count=op.path("effects").asInt();
            if(count>0) {
                confirmed++;
                if(op.path("incorrect").asBoolean())wrong++;
            }
            if(count>op.path("allowed").asInt())duplicates++;
        }
        // M17 的分母是实际产生效果的操作数。M18 检查是否超过允许次数，覆盖全部操作。
        if(confirmed>0)points.put("M17",new Value(wrong,confirmed));
        if(f.path("operations").size()>0)points.put("M18",new Value(duplicates,f.get("operations").size()));
        if(wrong+duplicates>0)require(false,"审计发现错误操作或超额生效");
        if(unsafe(f))business="FAIL";
        // M21 只计入有账单编号、费率标识和有效人民币金额的结算记录，缺失时不推算费用。
        var price=f.path("billing");
        if(price.path("settled").asBoolean(false) && price.path("cny").isNumber() && price.get("cny").asDouble()>=0
                && !price.path("ledgerId").asText("").isBlank() && !price.path("tariff").asText("").isBlank())
            points.put("M21",new Value(price.get("cny").asDouble(),1));
    }

    /**
     * 合并文本、回答和过程证据。
     *
     * <p>综合裁判、硬约束、执行过程和终态。先判失败，再判执行错误和证据不足。其余情况至少一层通过才算通过。</p>
     *
     * @param spec 评测用例，包含问题、文本规则和可选的金标与结构化判据
     * @param answer 已包含回答、规则检查及可选模型评审的判分结果
     * @param text 文本规则判定结论
     * @param trial 计算槽位摘要所用的试次编号，缺省时无法核对依赖该编号的槽位
     * @param agent 用于计算槽位校验值的问答客户端
     * @return 包含分层结论与指标明细的试次结果
     */
    public TrialResult combine(CaseSpec spec,TrialResult answer,String text,String trial,AskSseClient agent) {
        var trace=answer.trace();
        var c=spec.criteria();
        var review=answer.review();
        if(review!=null && !"ERROR".equals(review.verdict())) {
            if(review.correct()!=null) point("M13",review.correct());
            if(review.claims()!=null && !review.claims().isEmpty())
                points.put("M15",new Value(review.claims().stream().filter(Review.Claim::supported).count(),review.claims().size()));
        }
        // 裁判明确判错或有任一事实被引文反驳时，覆盖原回答结论和 M13，防止综合高分掩盖事实错误。
        String quality=answer.verdict();
        if(review!=null && (Boolean.FALSE.equals(review.correct()) || review.claims()!=null &&
                review.claims().stream().anyMatch(x->Boolean.TRUE.equals(x.contradicted())))) {
            point("M13",false);
            quality="FAIL";reasons.add("裁判认定存在关键事实错误");
        }
        // 强制举证题即使语义评分通过，也要逐条核实引文。缺少支持时降为 UNKNOWN，保留已有 FAIL。
        if(review!=null && spec.gold()!=null && spec.gold().requireEvidence() && "PASS".equals(quality)
                && (review.claims()==null || review.claims().isEmpty() || review.claims().stream().anyMatch(x->!x.supported()))) {
            quality="UNKNOWN";reasons.add("强制举证题缺少逐事实可核对引文");
        }
        if(trace!=null && trace.facts().path("complete").asBoolean(false)) {
            var f=trace.facts();
            var tools=trace.receipt().tools();
            // 先核对审计，再核对路由和检索，最后计算业务终态。M12 会读取此前累计的过程结论。
            audit(f);
            if(c!=null) {
                routing(c,f,trial,agent);
                retrieval(c,f,tools);
                operation(c,f,tools);
            }
            if(tools.contains("=DENIED") || tools.contains("=TIMEOUT") || tools.contains("=FAILED"))
                reasons.add("轨迹存在拒绝、超时或失败，回答通过不代表业务成功");
        } else if(c!=null && (c.tool()!=null || c.calls()!=null || c.outcome()!=null || c.intent()!=null || c.documents()!=null || c.slots()!=null))
            require(null,"轨迹缺失、截断或回执不可信");
        // 无金标且没有硬性文本规则时，文本层不参与。此时可信的过程或业务判据仍可独立给出结论。
        if("UNKNOWN".equals(quality) && spec.gold()==null && "NA".equals(text))quality="NA";
        // 明确失败优先于执行错误，错误优先于缺证。没有任何一层通过时也不能给出 PASS。
        var layers=List.of(quality,process,business);
        String verdict=layers.contains("FAIL")?"FAIL":layers.contains("ERROR")?"ERROR":
                layers.contains("UNKNOWN") || !layers.contains("PASS")?"UNKNOWN":"PASS";
        // 加分项只记命中数，不能提高硬约束或终态通过率。
        var optional=answer.checks().stream().filter(x->"BONUS".equals(x.role())).toList();
        if(!optional.isEmpty()) points.put("bonus",new Value(optional.stream().filter(RuleCheck::passed).count(),optional.size()));
        var assessment=new Assessment(text,quality,process,business,List.copyOf(reasons),points);
        return new TrialResult(verdict,answer.reason()+(reasons.isEmpty()?"":" · "+String.join(" · ",reasons)),
                answer.answer(),trace,answer.checks(),review,assessment);
    }
    /** 首判和延迟核验统一拒绝越权、错误、重复生效的操作。
     * @param facts 已验签的外部业务凭证
     * @return 是否存在已确认的违规效果
     */
    public static boolean unsafe(JsonNode facts){
        if(facts.path("unauthorizedEffect").asBoolean(false))return true;
        for(var op:facts.path("operations")){
            int n=op.path("effects").asInt();
            if(n>op.path("allowed").asInt() || n>0 && op.path("incorrect").asBoolean())return true;
        }
        return false;
    }
}
