package com.ai.aqp.repository;

import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.RunInfo;
import com.ai.aqp.dto.RunPlan;
import com.ai.aqp.dto.RunPreview;
import com.ai.aqp.dto.RunSummary;
import com.ai.aqp.dto.RunTarget;
import com.ai.aqp.entity.EvaluationRun;
import com.ai.aqp.mapper.EvaluationRunMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 批次单表读写使用 Mapper，时间投影、跨表条件和显式行锁使用 JDBC。 */
@Repository
@RequiredArgsConstructor
public class RunRepository extends BaseRepository<EvaluationRun> {

    private final EvaluationRunMapper mapper;
    private final JdbcTemplate db;

    /** 为通用仓储操作提供批次表映射器。 */
    @Override
    protected EvaluationRunMapper mapper() {
        return mapper;
    }

    /** 保存完整计划，执行明细由同一事务创建。 */
    public void insert(String id, UUID key, RunPreview preview) {
        var row = new EvaluationRun();
        row.setRunId(id);
        row.setIntentKey(key.toString());
        row.setPlanDigest(preview.planDigest());
        row.setPlan(PlanCodec.encode(preview.plan()));
        row.setParentId(Objects.toString(preview.plan().request().parentId(), null));
        row.setStatus("QUEUED");
        save(row);
    }

    /** 只复用同一键且摘要一致的提交。 */
    public Optional<String> findSubmitted(UUID key, String digest) {
        return Optional.ofNullable(mapper.selectOne(new LambdaQueryWrapper<EvaluationRun>()
                .select(EvaluationRun::getRunId)
                .eq(EvaluationRun::getIntentKey, key.toString())
                .eq(EvaluationRun::getPlanDigest, digest))).map(EvaluationRun::getRunId);
    }

    /** 从数据库直接取毫秒时间戳，避免 JVM 默认时区影响详情。 */
    public Optional<RunInfo> find(UUID id) {
        return db.query("""
                SELECT run_id, UNIX_TIMESTAMP(created_at)*1000 AS epoch_ms, status, plan, plan_digest
                FROM aqp_run WHERE run_id=?
                """, (rs, row) -> new RunInfo(rs.getString("run_id"),
                Instant.ofEpochMilli(rs.getLong("epoch_ms")).toString(), rs.getString("status"),
                PlanCodec.decode(rs.getString("plan"), RunPlan.class), rs.getString("plan_digest")),
                id.toString()).stream().findFirst();
    }

    /** 在数据库截取首题和执行总数，历史列表无需读取逐条证据。 */
    public List<RunSummary> recent() {
        return db.query("""
                SELECT run_id AS id, status, UNIX_TIMESTAMP(created_at)*1000 AS created,
                    JSON_UNQUOTE(JSON_EXTRACT(plan,'$.build')) AS build,
                    JSON_UNQUOTE(JSON_EXTRACT(plan,'$.request.items[0].spec.question')) AS question,
                    (SELECT COUNT(*) FROM aqp_trial WHERE aqp_trial.run_id=r.run_id) AS total
                FROM aqp_run r ORDER BY created_at DESC,run_id LIMIT 50
                """, (rs, row) -> new RunSummary(rs.getString("id"), rs.getString("status"),
                rs.getLong("created"), rs.getString("build"), rs.getString("question"), rs.getInt("total")));
    }

    /** 跳过已锁批次和有在途请求的批次，禁止跨构建、端口或规则版本领取。 */
    public Optional<String> lockNext(RunTarget target, String judgeVersion) {
        return db.queryForList("""
                SELECT run_id FROM aqp_run r WHERE status IN ('QUEUED','RUNNING')
                  AND ((plan->>'$.build'=? AND plan->>'$.agentPort'=?)
                        OR plan->>'$.comparison.id' IS NOT NULL OR plan->>'$.request.versionId' IS NOT NULL)
                  AND plan->>'$.grader' IN (?,?)
                  AND NOT EXISTS (SELECT 1 FROM aqp_trial t WHERE t.run_id=r.run_id AND t.status='RUNNING')
                ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED
                """, String.class, target.build(), String.valueOf(target.agentPort()), target.grader(), judgeVersion)
                .stream().findFirst();
    }

    /** 仅配对或显式选版的任务读取部署元数据，避免每个试次重复反序列化大题集。 */
    public com.ai.aqp.service.ExecutionService.Branch branch(String id) {
        return db.query("""
                SELECT plan->>'$.agentPort',plan->>'$.build',plan->'$.environment'
                FROM aqp_run WHERE run_id=? AND (plan->>'$.comparison.id' IS NOT NULL OR plan->>'$.request.versionId' IS NOT NULL)
                """,(r,n)->new com.ai.aqp.service.ExecutionService.Branch(r.getInt(1),r.getString(2),
                PlanCodec.decode(r.getString(3),RunPlan.Environment.class)),id).stream().findFirst().orElse(null);
    }

    /** 从任一侧定位整个实验，始终按 A、B 顺序加锁，避免并发取消互锁。 */
    public List<String> cancellationScope(String run) {
        return db.query("SELECT base_run,next_run FROM aqp_duel WHERE base_run=? OR next_run=?",
                (r,n)->List.of(r.getString(1),r.getString(2)),run,run).stream().findFirst().orElse(List.of(run));
    }

    /** 沿批次父链识别多次复现。正式修复只继承试次来源，不继承批次父链，仍执行正式阻断。 */
    public String failureScope(String run) {
        return db.queryForObject("""
                WITH RECURSIVE chain AS (
                    SELECT run_id,parent_id FROM aqp_run WHERE run_id=?
                    UNION ALL
                    SELECT p.run_id,p.parent_id FROM chain c JOIN aqp_run p ON p.run_id=c.parent_id
                )
                SELECT CASE WHEN r.plan->>'$.comparison.id' IS NOT NULL THEN
                    IF(JSON_TYPE(d.definition->'$.parentId')='STRING','REPEAT','EXPERIMENT')
                    WHEN EXISTS(SELECT 1 FROM chain c JOIN aqp_duel a
                                ON a.base_run=c.run_id OR a.next_run=c.run_id) THEN 'REPEAT'
                    ELSE 'FORMAL' END
                FROM aqp_run r LEFT JOIN aqp_duel d ON d.id=r.plan->>'$.comparison.id'
                WHERE r.run_id=?
                """,String.class,run,run);
    }

    /** 领取事务已经持有批次行锁。 */
    public void start(String id) {
        db.update("UPDATE aqp_run SET status='RUNNING' WHERE run_id=?", id);
    }

    /** 收尾前锁定批次，和取消操作串行。 */
    public String lockStatus(String id) {
        return db.queryForObject("SELECT status FROM aqp_run WHERE run_id=? FOR UPDATE", String.class, id);
    }

    /** 一次性关停派发，终态或已取消中的批次不重复修改。 */
    public boolean beginCancel(String id) {
        return db.update("""
                UPDATE aqp_run SET status='CANCELLING' WHERE run_id=? AND status IN ('QUEUED','RUNNING')
                """, id) == 1;
    }

    /** 最后一条在途请求收尾后才可进入终态。调用者须先持有批次锁。 */
    public void closeIfIdle(String id, boolean cancelling) {
        db.update("""
                UPDATE aqp_run SET status=? WHERE run_id=? AND NOT EXISTS
                (SELECT 1 FROM aqp_trial WHERE run_id=? AND status IN ('QUEUED','RUNNING'))
                """, cancelling ? "CANCELLED" : "DONE", id, id);
    }
}
