package com.ai.aqp.controller;

import com.ai.aqp.service.impl.*;
import com.ai.aqp.dto.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import static com.ai.aqp.exception.EvaluationException.invalid;

/**
 * 提供批次指标、纳入样本明细和跨批次对比接口。
 *
 * <p>V2.2 标准指标接口，与报告页复用同一鉴权、计算和配对服务。</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/aqp/v1/runs/{id}")
public class MetricController {
    private final ReportService reports;
    private final com.ai.aqp.repository.TrialRepository trials;

    /**
     * 读取批次指标，查询不写入归档。
     *
     * <p>返回原始试次的指标清单。终态快照按版本幂等归档，追加重判不重写初始结论。</p>
     *
     * @param id 评测批次编号
     * @return 批次的标准指标列表
     */
    @GetMapping("/metrics")
    public List<ReportService.Indicator> metrics(@PathVariable UUID id) {
        return reports.metrics(id);
    }

    /**
     * 分页查询指定指标对应的试次，可同时查看纳入项和排除项。
     *
     * <p>游标按冻结执行顺序定位，含未纳入项，支持按结论和标签过滤。</p>
     *
     * @param id 评测批次编号
     * @param metric 待查看的指标编号
     * @param cursor 过滤后的零基偏移量，首页传 0，下一页沿用响应中的 next
     * @param limit 本次最多返回的记录数
     * @param verdict 已有结果时匹配判定类别，否则匹配执行状态，空串表示不限
     * @param tag 与用例的整个 tags 字段精确匹配，空串表示不限
     * @return 指标、筛选后的总数、本页试次与纳入标记。next 为 -1 时无下一页
     * @throws com.ai.aqp.exception.EvaluationException 分页参数无效或批次中没有指定指标时
     */
    @GetMapping("/metrics/{metric}/items")
    public Map<String,Object> items(@PathVariable UUID id,@PathVariable String metric,
            @RequestParam(defaultValue="0") int cursor,@RequestParam(defaultValue="50") int limit,
            @RequestParam(defaultValue="") String verdict,@RequestParam(defaultValue="") String tag) {
        if(cursor<0 || limit<1 || limit>100) throw invalid("游标或分页大小不合法");
        var m=reports.metrics(id).stream().filter(x->x.id().equals(metric)).findFirst()
                .orElseThrow(()->invalid("未知指标"));
        // 指标的 included 只用于逐条标记。分页保留未纳入的试次，方便核查分母为何变小。
        var ids=new HashSet<>(m.included());
        return trials.metricPage(id,m,ids,cursor,limit,verdict,tag);
    }

    /**
     * 对齐基线和当前批次的试次，只读返回差异。
     *
     * @param id 评测批次编号
     * @param baseline 基线批次编号
     * @return 逐项配对差异
     */
    @GetMapping("/comparison")
    public List<ReportService.Pair> compare(@PathVariable UUID id,@RequestParam UUID baseline) {
        return reports.compare(baseline,id);
    }
}
