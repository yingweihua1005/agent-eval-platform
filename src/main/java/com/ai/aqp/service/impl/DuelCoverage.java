package com.ai.aqp.service.impl;

import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.*;
import com.ai.aqp.dto.Duel.*;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/**
 * 比较版本配置并统计实验题目可验证的能力范围。
 *
 * <p>以冻结判据计算每侧预期分母，与执行后的实际纳入数分开。缺测不能用其他能力的通过代替。</p>
 */
final class DuelCoverage {
    /** 限制实例化，提供运行清单差异比较和用例判据覆盖检查。 */
    private DuelCoverage() {}

    /**
     * 按字段名排序比较两份清单的顶层字段。新增、删除或值不同都记为一项差异，嵌套结构不拆分。
     *
     * @param left 基线运行清单
     * @param right 候选运行清单
     * @return 两侧运行清单的配置差异
     */
    static List<Diff> differences(String left,String right) {
        var a=PlanCodec.decode(left,JsonNode.class);
        var b=PlanCodec.decode(right,JsonNode.class);
        var keys=new TreeSet<String>();
        a.fieldNames().forEachRemaining(keys::add);
        b.fieldNames().forEachRemaining(keys::add);
        return keys.stream().filter(k->!Objects.equals(a.get(k),b.get(k)))
                .map(k->new Diff(k,a.path(k).asText(null),b.path(k).asText(null))).toList();
    }

    /**
     * 统计计划中的各项判据覆盖情况。
     *
     * <p>不以题面关键词推定工具已覆盖。明确声明的工具名和参数、结果期望才算计划证据。</p>
     *
     * @param changes 两个版本间的配置差异
     * @param request 批次用例、重复次数和来源信息
     * @return 计划中的各项判据覆盖情况
     */
    static Coverage inspect(List<Diff> changes,RunRequest request) {
        int tools=0,args=0,outcomes=0,retrieval=0,answers=0,n=request.repeats();
        var names=new TreeSet<String>();
        var gaps=new LinkedHashSet<String>();
        // 按重复次数统计计划覆盖量。NONE 也声明了工具选择，参数覆盖则要求提供非空参数表。
        for(var item:request.items()){
            var s=item.spec();
            if(s.gold()!=null)answers+=n;
            var c=s.criteria();
            if(c==null)continue;
            if(c.tool()!=null || c.calls()!=null){tools+=n;c.expectedCalls().forEach(call->names.add(call.name()));}
            if(c.expectedCalls().stream().anyMatch(call->call.parameters()!=null&&!call.parameters().isEmpty()))args+=n;
            if(c.outcome()!=null)outcomes+=n;
            if(c.documents()!=null && !c.documents().isEmpty())retrieval+=n;
        }
        for(var d:changes) {
            switch(d.field()) {
                case "mainTools","tools","mcpEnabled" -> {
                    if(tools==0)gaps.add("M10 缺少工具选择判据");
                    if(args==0)gaps.add("M11 缺少参数判据");
                    if(outcomes==0)gaps.add("M12 缺少任务终态判据");
                    if(!"mcpEnabled".equals(d.field())){
                        // 两侧工具清单中共同出现的名称相互抵消，只对新增或移除的工具逐个检查参数和终态标注。
                        var changed=new TreeSet<String>();
                        for(String side:List.of(Objects.toString(d.before(),""),Objects.toString(d.after(),"")))
                            for(String key:side.split(","))if(!key.isBlank() && !changed.add(key.strip()))changed.remove(key.strip());
                        for(String name:changed){
                            if(!names.contains(name))gaps.add("未覆盖工具 "+name);
                            else {
                                var relevant=request.items().stream().map(i->i.spec().criteria())
                                        .filter(c->c!=null && c.expectedCalls().stream().anyMatch(call->name.equals(call.name()))).toList();
                                if(relevant.stream().flatMap(c->c.expectedCalls().stream()).noneMatch(c->name.equals(c.name())&&c.parameters()!=null&&!c.parameters().isEmpty()))
                                    gaps.add(name+" 缺少 M11 参数判据");
                                if(relevant.stream().noneMatch(c->c.outcome()!=null))gaps.add(name+" 缺少 M12 结果判据");
                            }
                        }
                    }
                }
                case "retrieval","knowledgeVersion","knowledgeEnabled" -> {
                    if(retrieval==0)gaps.add("M07–M09 缺少检索相关性标注");
                }
                case "model","modelEndpoint","prompt" -> {
                    if(answers==0)gaps.add("M13–M15 缺少回答质量金标");
                }
                default -> { /* 其他配置变化由通用执行指标及用户声明的专项判据核对。 */ }
            }
        }
        return new Coverage(request.items().size()*n,tools,args,outcomes,retrieval,answers,List.copyOf(gaps),gaps.isEmpty());
    }
}
