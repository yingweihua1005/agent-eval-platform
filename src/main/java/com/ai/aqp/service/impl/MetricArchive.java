package com.ai.aqp.service.impl;

import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 保存已完成批次的指标快照和跨批次配对明细，供历史复核。
 *
 * <p>仅归档已结束批次。幂等键包含算法版本，不允许新版本覆盖旧签核数据。</p>
 */
@Service
@RequiredArgsConstructor
public class MetricArchive {
    private final JdbcTemplate db;
    /** 区分历史指标口径的归档算法版本。 */
    public static final String VERSION="2.3.0";
    /** 客服指标与旧版归档互不覆盖。 */
    public static final String AICS_VERSION="aics-metrics-v1";

    /** 只接受同一批次、计划摘要和算法版本的终态快照。
     * @param id 批次编号
     * @return 未完成或尚未归档时返回空，调用者可按原始证据即时计算
     */
    public Optional<List<ReportService.Indicator>> find(UUID id){
        return db.queryForList("""
            SELECT s.indicators FROM aqp_metric_snapshot s JOIN aqp_run r USING(run_id)
            WHERE s.run_id=? AND s.version=IF(r.plan->>'$.environment.policy'='aics-criteria-v1/aics-metrics-v1',
                'aics-metrics-v1',?) AND r.plan_digest=s.plan_digest AND r.status IN ('DONE','CANCELLED')
            """,String.class,id.toString(),VERSION).stream().findFirst()
            .map(body->List.of(PlanCodec.decode(body,ReportService.Indicator[].class)));
    }

    /** 按主键轮转扫描缺失的终态快照。失败记录留给下一轮，避免阻塞其他批次。
     * @param after 上一页最后一行自增编号
     * @param aics 按冻结策略在分页前分流，旧计划缺省为原协议
     * @return 待归档行号和业务编号
     */
    public List<Map<String,Object>> pending(long after, boolean aics){
        return db.queryForList("""
            SELECT r.id,r.run_id FROM aqp_run r WHERE r.id>? AND r.status IN ('DONE','CANCELLED')
            AND (COALESCE(r.plan->>'$.environment.policy','')='aics-criteria-v1/aics-metrics-v1')=?
            AND NOT EXISTS (SELECT 1 FROM aqp_metric_snapshot s WHERE s.run_id=r.run_id AND s.version=IF(
                r.plan->>'$.environment.policy'='aics-criteria-v1/aics-metrics-v1','aics-metrics-v1',?))
            ORDER BY r.id LIMIT 8
            """,after,aics,VERSION);
    }

    /**
     * 归档已结束批次的指标定义和原始观测值。
     *
     * <p>按批写分层观测，指标清单同时记录实际纳入的试次，原文始终在试次表。</p>
     *
     * @param detail 已结束批次的原始执行记录
     * @param indicators 按当前口径从原始记录计算的指标
     */
    @Transactional
    public void seal(RunDetail detail,List<ReportService.Indicator> indicators) {
        var run=detail.run();
        String version=run.plan().environment()!=null && "aics-criteria-v1/aics-metrics-v1".equals(
                run.plan().environment().policy()) ? AICS_VERSION : VERSION;
        if (indicators.stream().anyMatch(value->!version.equals(value.version()))) {
            throw new IllegalStateException("归档口径与冻结协议不匹配");
        }
        if (!Set.of("DONE","CANCELLED").contains(run.status())) return;
        // 以批次和指标版本保留首份快照。驱动报告未新增时提前返回，后续定义和观测也用唯一键避免覆盖。
        int inserted=db.update("""
                INSERT INTO aqp_metric_snapshot(run_id,version,plan_digest,indicators) VALUES (?,?,?,?)
                ON DUPLICATE KEY UPDATE run_id=run_id
                """,run.id(),version,run.digest(),PlanCodec.encode(indicators));
        if (inserted==0)return;
        db.batchUpdate("""
                INSERT INTO aqp_metric_definition(metric_id,version,label,unit,direction) VALUES (?,?,?,?,?)
                ON DUPLICATE KEY UPDATE version=version
                """,indicators.stream().map(m->new Object[]{m.id(),version,m.name(),m.unit(),
                        m.id().compareTo("M16")>=0?"MAX":"MIN"}).toList());
        db.batchUpdate("""
                INSERT INTO aqp_metric_observation(run_id,version,trial_id,evidence) VALUES (?,?,?,?)
                ON DUPLICATE KEY UPDATE trial_id=trial_id
                """,detail.trials().stream().map(t->new Object[]{run.id(),version,t.id(),
                        PlanCodec.encode(t.result()==null?null:t.result().assessment())}).toList());
    }

    /**
     * 保存两个批次的逐项配对结果。
     *
     * <p>已完结的比较结果按有序的两批身份单独封存，不保存运行中的临时配对。</p>
     *
     * @param baseline 基线批次编号
     * @param candidate 候选批次编号
     * @param rows 两批报告的配对结果
     */
    @Transactional
    public void pair(UUID baseline,UUID candidate,List<ReportService.Pair> rows) {
        db.update("""
                INSERT INTO aqp_comparison_pair(baseline,candidate,version,pairs) SELECT ?,?,?,? FROM DUAL
                WHERE (SELECT COUNT(*) FROM aqp_run WHERE run_id IN (?,?) AND status IN ('DONE','CANCELLED'))=2
                ON DUPLICATE KEY UPDATE version=version
                """,baseline.toString(),candidate.toString(),VERSION,PlanCodec.encode(rows),baseline.toString(),candidate.toString());
    }
}
