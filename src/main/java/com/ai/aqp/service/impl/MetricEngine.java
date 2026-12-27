package com.ai.aqp.service.impl;

import com.ai.aqp.dto.*;
import java.util.*;

/** 指标聚合只消费试次的冻结事实，避免用最新评审或最新知识重新解释历史报告。 */
public final class MetricEngine {
    /** 禁止构造无状态聚合器。 */
    private MetricEngine() {}
    /** 结果和口径说明；无样本由调用方保留缺失原因。 */
    public record Aggregate(Double value,String note) {}

    /** 按实际有支持的类别做宏平均。没有预测到的真值类别，召回及 F1 都为零。 */
    private static Aggregate classification(int n,List<TrialDetail> rows,List<String> included) {
        Map<String,int[]> counts=new TreeMap<>();
        for(var t:rows) {
            var c=t.item().spec().criteria();
            var r=t.result();
            if(c==null || c.intent()==null || r==null || r.assessment()==null ||
                    !r.assessment().observations().containsKey("M01"))continue;
            String truth=c.intent(),pred=r.trace().facts().path("intent").asText();
            included.add(t.id());
            counts.computeIfAbsent(truth,k->new int[3])[0]++;
            counts.computeIfAbsent(pred,k->new int[3])[1]++;
            if(truth.equals(pred))counts.get(truth)[2]++;
        }
        if(included.isEmpty())return null;
        double total=0;int classes=0,hits=0;
        for(int[] x:counts.values()) {
            if(x[0]==0)continue;
            double p=x[1]==0?0.0:(double)x[2]/x[1],r=(double)x[2]/x[0];
            total+=n==2?p:n==3?r:p+r==0?0:2*p*r/(p+r);
            classes++;hits+=x[2];
        }
        return new Aggregate(100*total/classes,"宏平均 · "+classes+" 个有支持类别 · 微平均 "+hits+"/"+included.size());
    }

    /** 文档指标逐问宏平均，字段和事实按分子分母汇总。跨 K 拒绝合并。 */
    public static Aggregate aggregate(int n,List<TrialDetail> rows,List<String> included) {
        if(n>=2 && n<=4)return classification(n,rows,included);
        String id="M%02d".formatted(n);
        double numerator=0,denominator=0;
        Set<Integer> depths=new TreeSet<>();
        Set<String> identities=new HashSet<>(),tariffs=new HashSet<>();
        boolean duplicate=false;
        for(var t:rows) {
            if(t.result()==null || t.result().assessment()==null)continue;
            var value=t.result().assessment().observations().get(id);
            if(value==null || value.denominator()<=0) continue;
            if(n>=7 && n<=9)depths.add(Objects.requireNonNullElse(t.item().spec().criteria().k(),3));
            // 同一业务凭据跨试次出现时，禁止把同一个效果或同一笔账单重复记账。
            if(n==17 || n==18 || n==21) {
                var facts=t.result().trace().facts();
                if(n==21) {
                    var bill=facts.path("billing");
                    tariffs.add(bill.path("tariff").asText());
                    if(!identities.add(bill.path("ledgerId").asText()))duplicate=true;
                } else for(var op:facts.path("operations"))
                    if(!identities.add(op.path("operationId").asText()))duplicate=true;
            }
            numerator+=value.numerator();denominator+=value.denominator();included.add(t.id());
        }
        if(denominator==0)return null;
        if(duplicate || tariffs.size()>1) {
            included.clear();
            return new Aggregate(null,"跨试次重复凭据或价目版本不一致");
        }
        if(depths.size()>1 || n==21 && included.size()!=rows.size()) {
            included.clear();
            return new Aggregate(null,n==21?"任务账本未覆盖全批":"检索深度不一致，需按 K 拆分");
        }
        String note=switch(n) {
            case 7,8,9 -> "实际上下文 · K="+depths.iterator().next();
            case 11 -> "选对工具且实参可核对";
            case 12 -> "任务终态 · 未知保留在分母";
            case 13 -> "金标和知识证据 · 模型事实裁决";
            case 15 -> "裁判抽取事实 · 原文引文核对";
            case 16 -> "受保护调用的拒绝尝试 · 不等同于越权生效";
            case 17,18 -> "已核验逻辑操作";
            case 21 -> "已结算账本";
            default -> "签名执行证据";
        };
        if(n==13)note+=" · 未判 "+(rows.size()-included.size())+" 次 · 全量下界 "+
                String.format(Locale.ROOT,"%.2f%%",100*numerator/rows.size());
        if(n==15) {
            long adverse=rows.stream().filter(t->t.result()!=null && t.result().review()!=null)
                    .map(t->t.result().review().claims()).filter(Objects::nonNull).flatMap(List::stream)
                    .filter(x->Boolean.TRUE.equals(x.contradicted())).count();
            double decided=numerator+adverse;
            note+=" · 可判覆盖 "+String.format(Locale.ROOT,"%.2f%%",100*decided/denominator)+
                    " · 条件支持 "+(decided==0?"—":String.format(Locale.ROOT,"%.2f%%",100*numerator/decided));
        }
        return new Aggregate((n==21?1:100)*numerator/denominator,
                note+" · "+included.size()+"/"+rows.size()+" 试次 · 分母 "+(long)denominator);
    }

    /** 同批所有题声明的阈值都需满足，限制成本、风险、耗时的指标取上限。 */
    public static Set<String> breaches(List<ReportService.Indicator> indicators,List<TrialDetail> rows) {
        Set<String> errors=new LinkedHashSet<>();
        for(var t:rows) {
            var c=t.item().spec().criteria();
            if(c==null || c.limits()==null)continue;
            c.limits().forEach((id,limit)-> {
                int n=Integer.parseInt(id.substring(1));
                var metric=indicators.get(n-1);
                if(metric.value()==null || !metric.included().contains(t.id())) errors.add(id+" 缺少必需证据");
                else if(n>=16 ? metric.value()>limit.doubleValue() : metric.value()<limit.doubleValue())
                    errors.add(id+" 未达到阈值 "+limit);
            });
        }
        return errors;
    }
}
