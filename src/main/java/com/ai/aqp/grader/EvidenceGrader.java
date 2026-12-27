package com.ai.aqp.grader;

import com.ai.aqp.client.AskSseClient;
import com.ai.aqp.dto.*;
import com.ai.aqp.dto.Assessment.Value;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** 每个试次独立计算，不从模型措辞推断调用成功。仅在持有可信回执时计算过程指标。 */
public final class EvidenceGrader {
    private final Map<String,Value> points=new TreeMap<>();
    private final List<String> reasons=new ArrayList<>();
    private String process="NA",business="NA";

    /** 明确违反优先，其次为缺证；未声明的过程不会替代答案判据。 */
    private void require(Boolean ok,String reason) {
        if (ok==null || !ok) reasons.add(reason);
        if (Boolean.FALSE.equals(ok)) process="FAIL";
        else if (ok==null && !"FAIL".equals(process)) process="UNKNOWN";
        else if ("NA".equals(process)) process="PASS";
    }

    /** 记录单决策点二值结果。 */
    private void point(String id,boolean value) { points.put(id,new Value(value?1:0,1)); }

    /** 以实际进入上下文的去重文档为准，未检索或超时保持不可判，明确空集计零。 */
    private void retrieval(Criteria c,JsonNode facts,String tools) {
        var docs=c.documents();
        if(docs==null) return;
        if(!facts.path("documents").isArray() || !tools.contains("RAG_SEARCH/") ||
                !tools.contains("=FOUND") && !tools.contains("=EMPTY")) {
            require(null,"缺少可用检索结果");return;
        }
        int k=c.k()==null?3:c.k();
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
        points.put("M07",new Value((double)hits/docs.size(),1));
        points.put("M08",new Value(mrr,1));
        points.put("M09",new Value(dcg/ideal,1));
        require(hits>0,"前 "+k+" 条未命中标注文档");
    }

    /** 意图取受控路由决策；订单槽位使用同一次请求的指纹，不回显业务编号。 */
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
        var keys=new TreeSet<>(c.slots().keySet());
        actual.fieldNames().forEachRemaining(keys::add);
        int matches=0;
        for(var key:keys) if(c.slots().containsKey(key) && actual.has(key) &&
                agent.slot(trial,c.slots().get(key)).equals(actual.path(key).asText())) matches++;
        if(!keys.isEmpty())points.put("M05",new Value(matches,keys.size()));
        point("M06",matches==keys.size());require(matches==keys.size(),"槽位缺失、额外或值不符");
    }

    /** 单轮单决策契约要求恰好一个预期工具，NONE 要求零调用，成功返回不能弥补错误参数。 */
    private void operation(Criteria c,JsonNode f,String tools) {
        var calls=f.path("calls");
        boolean none="NONE".equals(c.tool());
        if(c.tool()!=null) {
            boolean selected=none?calls.isEmpty():calls.size()==1 && c.tool().equals(calls.path(0).path("name").asText());
            point("M10",selected);
            require(selected,tools.contains("=DENIED")?"授权被拒，未执行指定工具":"工具选择或调用次数不符合预期");
            if(selected && !none) {
                var actual=calls.path(0);
                require("SUCCESS".equals(actual.path("status").asText()),"工具没有成功返回");
                if(c.parameters()!=null) {
                    var args=actual.path("parameters");
                    if(!args.isObject())require(null,"实参未获准采集");
                    else {
                        boolean match=args.size()==c.parameters().size() && c.parameters().entrySet().stream()
                                .allMatch(e->e.getValue().equals(args.path(e.getKey()).textValue()));
                        point("M11",match);require(match,"参数不符或存在额外字段");
                    }
                }
            }
        }
        if(c.outcome()==null)return;
        // 只认定受控路由的真实终态或单一公开工具的数值回执，权限不足不等于空订单。
        String result=f.path("outcome").textValue();
        if(calls.size()==1 && "SUCCESS".equals(calls.get(0).path("status").asText()) && calls.get(0).has("result"))
            result=calls.get(0).path("result").textValue();
        if(result==null || Set.of("DENIED","UNAVAILABLE","ASK").contains(result)) {
            business="UNKNOWN";reasons.add("缺少有效业务终态，无法确认任务完成");
        } else {
            business=c.outcome().equals(result)?"PASS":"FAIL";
            if("FAIL".equals(business))reasons.add("实际终态与标注不符");
        }
        point("M12","PASS".equals(business) && !Set.of("FAIL","UNKNOWN").contains(process));
    }

    /** 业务审计事件必须由签名端提供，拒绝请求本身不构成越权；缺写入审计不补零。 */
    private void audit(JsonNode f) {
        if(f.path("deniedAttempt").isBoolean())point("M16",f.get("deniedAttempt").booleanValue());
        if(f.path("unauthorizedEffect").asBoolean(false)) {
            point("M16",true);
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
        if(confirmed>0)points.put("M17",new Value(wrong,confirmed));
        if(f.path("operations").size()>0)points.put("M18",new Value(duplicates,f.get("operations").size()));
        if(wrong+duplicates>0)require(false,"审计发现错误操作或超额生效");
        var price=f.path("billing");
        if(price.path("settled").asBoolean(false) && price.path("cny").isNumber() && price.get("cny").asDouble()>=0
                && !price.path("ledgerId").asText("").isBlank() && !price.path("tariff").asText("").isBlank())
            points.put("M21",new Value(price.get("cny").asDouble(),1));
    }

    /** 综合裁判、硬约束、执行过程和终态。硬性失败先于未知，未知先于通过。 */
    public TrialResult combine(CaseSpec spec,TrialResult answer,String text,String trial,AskSseClient agent) {
        var trace=answer.trace();
        var c=spec.criteria();
        var review=answer.review();
        if(review!=null && !"ERROR".equals(review.verdict())) {
            if(review.correct()!=null) point("M13",review.correct());
            if(review.claims()!=null && !review.claims().isEmpty())
                points.put("M15",new Value(review.claims().stream().filter(Review.Claim::supported).count(),review.claims().size()));
        }
        String quality=answer.verdict();
        if(review!=null && (Boolean.FALSE.equals(review.correct()) || review.claims()!=null &&
                review.claims().stream().anyMatch(x->Boolean.TRUE.equals(x.contradicted())))) {
            point("M13",false);
            quality="FAIL";reasons.add("裁判认定存在关键事实错误");
        }
        if(review!=null && spec.gold()!=null && spec.gold().requireEvidence() && "PASS".equals(quality)
                && (review.claims()==null || review.claims().isEmpty() || review.claims().stream().anyMatch(x->!x.supported()))) {
            quality="UNKNOWN";reasons.add("强制举证题缺少逐事实可核对引文");
        }
        if(trace!=null && trace.facts().path("complete").asBoolean(false)) {
            var f=trace.facts();
            var tools=trace.receipt().tools();
            audit(f);
            if(c!=null) {
                routing(c,f,trial,agent);
                retrieval(c,f,tools);
                operation(c,f,tools);
            }
            if(tools.contains("=DENIED") || tools.contains("=TIMEOUT") || tools.contains("=FAILED"))
                reasons.add("轨迹存在拒绝、超时或失败，回答通过不代表业务成功");
        } else if(c!=null && (c.tool()!=null || c.outcome()!=null || c.intent()!=null || c.documents()!=null || c.slots()!=null))
            require(null,"轨迹缺失、截断或回执不可信");
        if("UNKNOWN".equals(quality) && spec.gold()==null && "NA".equals(text))quality="NA";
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
}
