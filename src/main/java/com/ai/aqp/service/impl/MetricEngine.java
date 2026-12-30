package com.ai.aqp.service.impl;

import com.ai.aqp.dto.*;
import java.util.*;

/**
 * 按指标定义汇总试次观测值并检查用例声明的阈值。
 *
 * <p>指标聚合只消费试次的冻结事实，避免用最新评审或最新知识重新解释历史报告。</p>
 */
public final class MetricEngine {
    /** 限制实例化，通过静态方法聚合批次指标并检查用例阈值。 */
    private MetricEngine() {}
    /**
     * 一个指标的聚合结果。
     *
     * <p>结果和口径说明；无样本由调用方保留缺失原因。</p>
     *
     * @param value 计算值
     * @param note 统计口径说明
     */
    public record Aggregate(Double value,String note) {}

    /**
     * 计算各有样本类别的宏平均分类指标。
     *
     * <p>没有预测到的真值类别，召回及 F1 都为零。</p>
     *
     * @param n 2、3、4 分别对应宏平均精确率、召回率和 F1
     * @param rows 用于统计的试次明细
     * @param included 用于收集纳入计算的试次编号
     * @return 有样本类别的宏平均值，无有效样本时返回 null
     */
    private static Aggregate classification(int n,List<TrialDetail> rows,List<String> included) {
        Map<String,int[]> counts=new TreeMap<>();
        for(var t:rows) {
            var c=t.item().spec().criteria();
            var r=t.result();
            if(c==null || c.intent()==null || r==null || r.assessment()==null ||
                    !r.assessment().observations().containsKey("M01"))continue;
            String truth=c.intent(),pred=r.trace().facts().path("intent").asText();
            included.add(t.id());
            // 三个计数依次是实际属于该类的次数、预测为该类的次数和预测正确的次数。
            counts.computeIfAbsent(truth,k->new int[3])[0]++;
            counts.computeIfAbsent(pred,k->new int[3])[1]++;
            if(truth.equals(pred))counts.get(truth)[2]++;
        }
        if(included.isEmpty())return null;
        double total=0;int classes=0,hits=0;
        for(int[] x:counts.values()) {
            // 只对实际出现的类别等权平均。某个真值类别从未被预测时，其精确率也按零计算。
            if(x[0]==0)continue;
            double p=x[1]==0?0.0:(double)x[2]/x[1],r=(double)x[2]/x[0];
            total+=n==2?p:n==3?r:p+r==0?0:2*p*r/(p+r);
            classes++;hits+=x[2];
        }
        return new Aggregate(100*total/classes,"宏平均 · "+classes+" 个有支持类别 · 微平均 "+hits+"/"+included.size());
    }

    /**
     * 根据指标定义汇总有效试次的指标值及统计说明。
     *
     * <p>文档指标逐问宏平均，字段和事实按分子分母汇总。跨 K 拒绝合并。</p>
     *
     * @param n 指标编号
     * @param rows 用于统计的试次明细
     * @param included 用于收集纳入计算的试次编号
     * @return 汇总指标及其统计说明，无有效观测时返回 null，整组不可合并时返回带原因且数值为空的结果并清空纳入列表
     */
    public static Aggregate aggregate(int n,List<TrialDetail> rows,List<String> included) {
        if(n>=2 && n<=4)return classification(n,rows,included);
        String id="M%02d".formatted(n);
        double numerator=0,denominator=0;
        Set<Integer> depths=new TreeSet<>();
        Set<String> identities=new HashSet<>(),tariffs=new HashSet<>();
        boolean duplicate=false;
        for(var t:rows) {
            if(t.result()==null || t.result().assessment()==null)continue;
            // 早期 M16 曾混入实际越权。只从可信原始回执读取拒绝标志，缺少观测时不当作零。
            if(n==16){
                var trace=t.result().trace();
                if(trace==null)continue;
                var facts=trace.facts();
                if(!facts.path("complete").asBoolean() || !facts.path("deniedAttempt").isBoolean())continue;
                included.add(t.id());
                numerator+=facts.path("deniedAttempt").asBoolean()?1:0;
                denominator++;
                continue;
            }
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
        // 重复凭证和混合价目都会使汇总失真。排除整组试次并保留原因，避免只统计其中一部分。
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
            case 16 -> "有明确鉴权记录的执行中，至少一次请求被拒的比例";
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
            // M15 主值以全部事实为分母。附加的条件支持率仅在有引文支持或反驳的事实内计算。
            double decided=numerator+adverse;
            note+=" · 可判覆盖 "+String.format(Locale.ROOT,"%.2f%%",100*decided/denominator)+
                    " · 条件支持 "+(decided==0?"—":String.format(Locale.ROOT,"%.2f%%",100*numerator/decided));
        }
        return new Aggregate((n==21?1:100)*numerator/denominator,
                note+" · "+included.size()+"/"+rows.size()+" 试次 · 分母 "+(long)denominator);
    }

    /**
     * 按各题声明的阈值核对批次汇总值。声明阈值的试次也必须纳入该指标，M16 起为上限，其他指标为下限。
     *
     * @param indicators 已计算的批次指标
     * @param rows 用于统计的试次明细
     * @return 去重后的指标编号与缺证或阈值未达标说明
     */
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
