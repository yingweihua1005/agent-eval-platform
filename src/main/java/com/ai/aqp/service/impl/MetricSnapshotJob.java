package com.ai.aqp.service.impl;

import com.ai.aqp.service.RunService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 按终态批次补齐指标快照，兼顾升级前的历史和重启中断的归档。 */
@Component
@RequiredArgsConstructor
public class MetricSnapshotJob {
    private final MetricArchive archive;
    private final com.ai.aqp.client.AskSseClient primary;
    private final ReportService reports;
    private final RunService runs;
    /** 只作扫描进度。重启从头扫描，跨实例通过既有唯一键防止覆盖。 */
    private long cursor;

    /** 逐批独立提交。归档失败留存原始执行记录，不重新请求 Agent 或模型裁判。 */
    @Scheduled(fixedDelay=3000)
    public void collect(){
        var page=archive.pending(cursor, primary.isAics());
        if(page.isEmpty())cursor=0;
        for(var row:page){
            cursor=((Number)row.get("id")).longValue();
            String id=row.get("run_id").toString();
            try{
                var key=UUID.fromString(id);
                var detail=runs.detail(key);
                archive.seal(detail,reports.indicators(key,detail.trials()));
            }catch(RuntimeException ex){
                org.slf4j.LoggerFactory.getLogger(getClass()).warn("批次指标归档失败，下一轮重试 批次={} 原因={}",id,ex.getClass().getSimpleName());
            }
        }
    }
}
