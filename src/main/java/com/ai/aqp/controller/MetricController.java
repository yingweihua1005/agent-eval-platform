package com.ai.aqp.controller;

import com.ai.aqp.service.impl.*;
import com.ai.aqp.dto.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import static com.ai.aqp.exception.EvaluationException.invalid;

/** V2.2 标准指标接口，与报告页复用同一鉴权、计算和配对服务。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/aqp/v1/runs/{id}")
public class MetricController {
    private final ReportService reports;
    private final MetricArchive archive;

    /** 返回原始试次的指标清单。终态快照按版本幂等归档，追加重判不重写初始结论。 */
    @GetMapping("/metrics")
    public List<ReportService.Indicator> metrics(@PathVariable UUID id) {
        var report=reports.report(id);
        archive.seal(report);
        return report.indicators();
    }

    /** 游标按冻结执行顺序定位，含未纳入项，支持按结论和标签过滤。 */
    @GetMapping("/metrics/{metric}/items")
    public Map<String,Object> items(@PathVariable UUID id,@PathVariable String metric,
            @RequestParam(defaultValue="0") int cursor,@RequestParam(defaultValue="50") int limit,
            @RequestParam(defaultValue="") String verdict,@RequestParam(defaultValue="") String tag) {
        if(cursor<0 || limit<1 || limit>100) throw invalid("游标或分页大小不合法");
        var report=reports.report(id);
        var m=report.indicators().stream().filter(x->x.id().equals(metric)).findFirst()
                .orElseThrow(()->invalid("未知指标"));
        var ids=new HashSet<>(m.included());
        var all=report.detail().trials().stream().filter(t->verdict.isEmpty() ||
                        verdict.equals(t.result()==null?t.status():t.result().verdict()))
                .filter(t->tag.isEmpty() || t.item().spec().context()!=null &&
                        tag.equals(t.item().spec().context().tags())).toList();
        int start=Math.min(cursor,all.size()),end=Math.min(start+limit,all.size());
        var items=all.subList(start,end).stream().map(t->Map.of("included",ids.contains(t.id()),"trial",t)).toList();
        return Map.of("metric",m,"total",all.size(),"next",end<all.size()?end:-1,"items",items);
    }

    /** 旧工作流地址继续可用，新入口同时归档比较位置。 */
    @GetMapping("/comparison")
    public List<ReportService.Pair> compare(@PathVariable UUID id,@RequestParam UUID baseline) {
        var result=reports.compare(baseline,id);
        archive.pair(baseline,id,result);
        return result;
    }
}
