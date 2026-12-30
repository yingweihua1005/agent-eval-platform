package com.ai.aqp.service.impl;

import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.*;
import com.ai.aqp.dto.Duel.*;
import com.ai.aqp.service.impl.ReportService.Report;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import static com.ai.aqp.exception.EvaluationException.conflict;

/**
 * 将两侧试次逐一配对，计算通过率变化、指标差异和按实体估计的效果区间。
 *
 * <p>仅对服务端预配对的两批放开已声明变量。普通报告仍执行原有的严格可比性检查。</p>
 */
final class DuelAnalysis {
    /** 限制实例化，提供对两侧已生成报告的静态配对分析。 */
    private DuelAnalysis() {}

    /**
     * 核验一侧报告与预注册版本和计划的归属。
     *
     * <p>逐侧核对版本、计划归属和冻结清单，防止任意历史报告被拼成实验。</p>
     *
     * @param job 已登记的对比实验
     * @param v 该侧的冻结版本
     * @param p 对应侧的运行计划
     * @param side 实验中的基线侧或候选侧
     * @throws com.ai.aqp.exception.EvaluationException 实验批次计划与对应的冻结目标不一致时
     */
    private static void verify(Job job,Version v,RunPlan p,String side) {
        var arm=p.comparison();
        var fields=PlanCodec.decode(v.manifest(),JsonNode.class);
        if(arm==null || !arm.id().equals(job.id()) || !arm.side().equals(side) ||
                !arm.versionId().equals(v.id()) || !p.environment().agent().equals(v.manifest()) ||
                !p.build().equals(fields.path("build").asText()) || p.agentPort()!=v.port()
                || !p.request().snapshotId().equals(job.request().snapshotId())
                || p.request().repeats()!=job.request().repeats())
            throw conflict("配对计划与冻结目标不一致，禁止比较");
    }

    /**
     * 确定试次无法纳入比较的原因。
     *
     * <p>未完成、无效、不可判、失联和未验签均显示具体排除原因。</p>
     *
     * @param p 对应侧的运行计划
     * @param t 待检查的试次明细
     * @return 首个排除原因，空字符串表示该侧试次可以参与配对
     */
    private static String excluded(RunPlan p,TrialDetail t) {
        if(!"DONE".equals(t.status())||t.result()==null)return t.status();
        var r=t.result();
        if(!Set.of("PASS","FAIL").contains(r.verdict()))return r.verdict()+" · "+r.reason();
        if(!p.accepts(r.trace()))return "未取得对应版本的可信回执";
        if(r.review()!=null && "ERROR".equals(r.review().verdict()))return "裁判异常";
        return "";
    }

    /**
     * 汇总各项指标在基线与候选侧的变化。
     *
     * <p>指标只在版本、单位、逐对纳入位置与可判范围一致时给差值。</p>
     *
     * @param a 基线批次报告
     * @param b 候选批次报告
     * @param matches 逐个试次位置的配对结果
     * @param complete 两侧是否已满足完整比较条件
     * @return 各项指标在基线与候选侧的变化
     */
    private static List<Delta> measures(Report a,Report b,List<Match> matches,boolean complete) {
        var result=new ArrayList<Delta>();
        for(var left:a.indicators()) {
            var right=b.indicators().stream().filter(m->m.id().equals(left.id())).findFirst().orElseThrow();
            // 两侧试次编号不同，按配对位置检查是否同时纳入。即使样本数相同，位置不同也不能相减。
            Set<String> x=new HashSet<>(left.included()),y=new HashSet<>(right.included());
            String state="";
            Double delta=null;
            if(!complete)state="任务未完整结束";
            else if(left.value()==null||right.value()==null)state="缺少数据";
            else if(!left.version().equals(right.version())||!left.unit().equals(right.unit()))state="口径不同";
            else if(matches.stream().anyMatch(t->x.contains(t.before())!=y.contains(t.after())))state="纳入样本不同";
            else if(matches.stream().anyMatch(t->x.contains(t.before())&&!t.reason().isEmpty()))state="含不可比试次";
            else {
                delta=right.value()-left.value();
                // 差值始终用候选减基线。M16 起的风险、耗时和成本指标越低越好，前面的质量指标越高越好。
                boolean lower=left.id().compareTo("M16")>=0;
                state=delta==0?"持平":(lower?delta<0:delta>0)?"改善":"退化";
            }
            result.add(new Delta(left.id(),left.name(),left.unit(),left.value(),right.value(),delta,state,x.size(),y.size()));
        }
        return result;
    }

    /**
     * 确定用例所属的统计实体标识。
     *
     * <p>显式标注同一实体的多道题合并。默认按用例归组，重复执行不增加实体数。</p>
     *
     * @param item 评测用例及其修订信息
     * @return 用例所属的统计实体标识
     */
    private static String entity(CaseItem item) {
        var context=item.spec().context();
        if(context!=null && context.tags()!=null) {
            for(String token:context.tags().split("[,，]")) {
                String value=token.strip();
                if(value.startsWith("entity=") && !value.substring(7).isBlank())
                    return "entity:"+value.substring(7).strip();
            }
        }
        return "case:"+item.caseId();
    }

    /**
     * 计算按完整实体等权估计的效果差与置信区间。
     *
     * <p>用有界变量的 Hoeffding 界，不做随机抽样。</p>
     *
     * @param matches 逐个试次位置的配对结果
     * @param request 批次用例、重复次数和来源信息
     * @param done 两侧批次是否均已结束
     * @return 按完整实体等权估计的效果差与置信区间
     */
    private static Interval interval(List<Match> matches,RunRequest request,boolean done) {
        var groups=new LinkedHashMap<String,IntSummaryStatistics>();
        var incomplete=new HashSet<String>();
        for(Match m:matches) {
            // 把一基位置还原成题目下标。实体内先按位置平均恢复与新增失败的净变化，再给每个完整实体同等权重。
            var key=entity(request.items().get((m.position()-1)/request.repeats()));
            var stats=groups.computeIfAbsent(key,k->new IntSummaryStatistics());
            if(!m.reason().isEmpty())incomplete.add(key);
            else stats.accept(switch(m.change()){
                case "恢复" -> 1;
                case "新增失败" -> -1;
                default -> 0;
            });
        }
        // 实体内任一次比较缺少可信配对，就排除整个实体，避免只保留有利位置后再计算平均差值。
        var clean=groups.entrySet().stream().filter(e->!incomplete.contains(e.getKey()))
                .mapToDouble(e->e.getValue().getAverage()).summaryStatistics();
        int n=(int)clean.getCount();
        if(!done||n==0)return new Interval(groups.size(),n,null,null,null,"未完整结束或没有完整实体");
        double mean=clean.getAverage()*100;
        if(n<2)return new Interval(groups.size(),n,mean,null,null,"独立实体不足 2 个，不估计区间");
        // 实体差值位于 [-1,1]，取双侧 95% 置信界，裁切到实际取值范围。
        double radius=100*Math.sqrt(2*Math.log(40.0)/n);
        return new Interval(groups.size(),n,mean,Math.max(-100,mean-radius),Math.min(100,mean+radius),
                "Hoeffding 95% 保守区间，假定实体独立，仅描述完整实体");
    }

    /**
     * 对齐两侧报告并分析变化。
     *
     * <p>按原题位置、修订和重复序号匹配，不能通过挪动或过滤失败试次提高通过率。</p>
     *
     * @param job 已登记的对比实验
     * @param left 基线冻结版本
     * @param right 候选冻结版本
     * @param changes 两个版本间的配置差异
     * @param a 基线批次报告
     * @param b 候选批次报告
     * @param scope 本次比较的适用范围
     * @param origin 实验来源
     * @return 双版本配对明细、统计和差异
     * @throws com.ai.aqp.exception.EvaluationException 两侧执行清单、裁判、实验变量不匹配，或试次位置与用例修订发生变化时
     */
    static Analysis compare(Job job,Version left,Version right,List<Diff> changes,Report a,Report b,String scope,String origin) {
        var p=a.detail().run().plan();
        var q=b.detail().run().plan();
        verify(job,left,p,"BASELINE");
        verify(job,right,q,"CANDIDATE");
        int repeats=p.request().repeats();
        int total=p.request().items().size()*repeats;
        if(!p.request().equals(q.request()) || !p.grader().equals(q.grader()) ||
                !p.environment().binding().equals(q.environment().binding()) ||
                !p.environment().policy().equals(q.environment().policy()) ||
                !p.environment().judge().equals(q.environment().judge()) ||
                a.detail().trials().size()!=total || b.detail().trials().size()!=total ||
                !new TreeSet<>(job.request().variables()).equals(new TreeSet<>(changes.stream().map(Diff::field).toList())))
            throw conflict("执行清单、裁判或实验变量不一致");
        var matches=new ArrayList<Match>();
        int win=0,loss=0,passed=0,failed=0;
        for(int i=0;i<total;i++) {
            var x=a.detail().trials().get(i);
            var y=b.detail().trials().get(i);
            if(x.position()!=i+1 || y.position()!=i+1 || !x.item().equals(y.item())
                    || !x.item().equals(p.request().items().get(i/repeats)))
                throw conflict("配对位置或用例修订发生变化");
            // 任一侧不可判都保留整对及排除原因，只有两侧都可判的位置才计入四种变化。
            String l=excluded(p,x),r=excluded(q,y);
            String reason=(l.isEmpty()?"":"基线 "+l)+(r.isEmpty()?"":" 候选 "+r);
            String change="不可比";
            if(reason.isEmpty()){
                boolean ok="PASS".equals(x.result().verdict());
                boolean next="PASS".equals(y.result().verdict());
                if(ok && next){passed++;change="均通过";}
                else if(ok){loss++;change="新增失败";}
                else if(next){win++;change="恢复";}
                else {failed++;change="均失败";}
            }
            matches.add(new Match(i+1,i%repeats+1,x.id(),y.id(),change,reason.strip()));
        }
        int count=win+loss+passed+failed;
        // 取消意味着停止运行，但两批都为 DONE 才计算指标差值和实体区间。摘要通过率仍按当前可比位置统计。
        boolean done="DONE".equals(job.baseState())&&"DONE".equals(job.nextState());
        boolean terminal=List.of(job.baseState(),job.nextState()).stream().allMatch(s->Set.of("DONE","CANCELLED").contains(s));
        var warnings=new LinkedHashSet<String>();
        if(!done)warnings.add("双方尚未全部完成，不给整批差值");
        if(count!=total)warnings.add((total-count)+" 对未纳入通过率，请核对两侧原始证据");
        if(changes.size()>1)warnings.add("多项配置同时变化，不作单因素归因");
        if("DATA".equals(scope))warnings.add("评测集仅供探索，可能包含未审修订");
        if(List.of(left,right).stream().anyMatch(v->"UNPINNED".equals(
                PlanCodec.decode(v.manifest(),JsonNode.class).path("knowledgeVersion").asText())))
            warnings.add("知识版本未锁定，知识相关结论仅供观察");
        for(var s:b.blockers())warnings.add("候选约束 · "+s);
        var coverage=DuelCoverage.inspect(changes,p.request());
        if(!coverage.sufficient())warnings.add("变更能力未覆盖，仅供探索，不能确认修复或放行");
        String status=!terminal?"运行中":!done?"已取消":loss>0?"存在新增失败":count<total?"证据不足":
                failed>0?"仍有失败":win>0?"出现恢复":"未发现新增失败";
        var summary=new Summary(total,count,win,loss,passed,failed,count==0?null:100.0*(passed+loss)/count,
                count==0?null:100.0*(passed+win)/count,status,List.copyOf(warnings));
        return new Analysis(job,left,right,changes,summary,matches,measures(a,b,matches,done),interval(matches,p.request(),done),coverage,origin,a,b);
    }
}
