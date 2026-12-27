package com.ai.aqp.service.impl;

import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 仅归档已结束批次。幂等键包含算法版本，不允许新版本覆盖旧签核数据。 */
@Service
@RequiredArgsConstructor
public class MetricArchive {
    private final JdbcTemplate db;
    private static final String VERSION="2.2.3";

    /** 按批写分层观测，指标清单同时记录实际纳入的试次，原文始终在试次表。 */
    @Transactional
    public void seal(ReportService.Report report) {
        var run=report.detail().run();
        if (!Set.of("DONE","CANCELLED").contains(run.status())) return;
        int inserted=db.update("""
                INSERT INTO aqp_metric_snapshot(run_id,version,plan_digest,indicators) VALUES (?,?,?,?)
                ON DUPLICATE KEY UPDATE run_id=run_id
                """,run.id(),VERSION,run.digest(),PlanCodec.encode(report.indicators()));
        if (inserted==0)return;
        db.batchUpdate("""
                INSERT INTO aqp_metric_definition VALUES (?,?,?,?,?)
                ON DUPLICATE KEY UPDATE version=version
                """,report.indicators().stream().map(m->new Object[]{m.id(),VERSION,m.name(),m.unit(),
                        m.id().compareTo("M16")>=0?"MAX":"MIN"}).toList());
        db.batchUpdate("""
                INSERT INTO aqp_metric_observation VALUES (?,?,?,?)
                ON DUPLICATE KEY UPDATE trial_id=trial_id
                """,report.detail().trials().stream().map(t->new Object[]{run.id(),VERSION,t.id(),
                        PlanCodec.encode(t.result()==null?null:t.result().assessment())}).toList());
    }

    /** 已完结的比较结果按有序的两批身份单独封存，不保存运行中的临时配对。 */
    @Transactional
    public void pair(UUID baseline,UUID candidate,List<ReportService.Pair> rows) {
        db.update("""
                INSERT INTO aqp_comparison_pair SELECT ?,?,?,? FROM DUAL
                WHERE (SELECT COUNT(*) FROM aqp_run WHERE run_id IN (?,?) AND status IN ('DONE','CANCELLED'))=2
                ON DUPLICATE KEY UPDATE version=version
                """,baseline.toString(),candidate.toString(),VERSION,PlanCodec.encode(rows),baseline.toString(),candidate.toString());
    }
}
