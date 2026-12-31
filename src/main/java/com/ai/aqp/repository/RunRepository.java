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

/**
 * 读写批次计划，按执行目标选择可运行批次并维护取消及收尾状态。
 *
 * <p>批次单表读写使用 Mapper，时间投影、跨表条件和显式行锁使用 JDBC。</p>
 */
@Repository
@RequiredArgsConstructor
public class RunRepository extends BaseRepository<EvaluationRun> {

    private final EvaluationRunMapper mapper;
    private final org.springframework.core.env.Environment environment;

    /** @return 当前协议是否限定为客服评测，旧计划没有策略字段时归属原协议 */
    public boolean customerMode() {
        return com.ai.aqp.codec.EvaluationWire.PROTOCOL.equals(environment.getProperty("AQP_AGENT_PROTOCOL"));
    }

    /**
     * 按批次冻结策略核对对外访问边界，支持旧计划策略缺失。
     * @param id 数据库内批次编号
     * @return 同协议且存在
     */
    public boolean visible(String id) {
        return Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM aqp_run WHERE run_id=?
              AND (COALESCE(plan->>'$.environment.policy','')='aics-criteria-v1/aics-metrics-v1')=?)
            """,Boolean.class,id,customerMode()));
    }

    /**
     * 在领取事务中锁同一目标，统一多个工作进程的并发上限。锁释放前试次状态已变为运行中。
     * @param id 本次候选批次编号，已取得行锁
     * @return 已注册且有空闲名额，旧协议沿用原队列
     */
    public boolean capacity(String id) {
        if (!customerMode()) return true;
        var branch=branch(id);
        int limit=com.ai.aqp.service.FrozenTargets.profile(branch.environment().agent())
                .path("limits").path("maxConcurrentTrials").asInt(0);
        if (limit<1 || db.queryForList("SELECT id FROM aqp_eval_target WHERE port=? AND enabled=1 FOR UPDATE",
                Long.class,branch.port()).isEmpty()) return false;
        return db.queryForObject("""
            SELECT COUNT(*) FROM aqp_trial t JOIN aqp_run r USING(run_id)
            WHERE t.status='RUNNING' AND r.plan->>'$.agentPort'=? AND
              r.plan->>'$.environment.policy'='aics-criteria-v1/aics-metrics-v1'
            """,Integer.class,String.valueOf(branch.port()))<limit;
    }
    private final JdbcTemplate db;

    /**
     * 获取批次表映射器。
     *
     * @return 批次表映射器
     */
    @Override
    protected EvaluationRunMapper mapper() {
        return mapper;
    }

    /**
     * 保存批次计划、摘要及幂等键。
     *
     * @param id 评测批次编号
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @param preview 包含冻结计划及摘要的预检结果
     */
    public void insert(String id, UUID key, RunPreview preview) {
        var row = new EvaluationRun();
        row.setCreatedBy(com.ai.aqp.security.Member.creator());
        row.setRunId(id);
        row.setIntentKey(key.toString());
        row.setPlanDigest(preview.planDigest());
        row.setPlan(PlanCodec.encode(preview.plan()));
        row.setParentId(Objects.toString(preview.plan().request().parentId(), null));
        row.setStatus("QUEUED");
        save(row);
    }

    /**
     * 查找可复用的已提交批次编号，未提交时为空。
     *
     * <p>只复用同一键且摘要一致的提交。</p>
     *
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @param digest 本次提交的计划摘要
     * @return 可复用的已提交批次编号，未提交时为空
     */
    public Optional<String> findSubmitted(UUID key, String digest) {
        return Optional.ofNullable(mapper.selectOne(new LambdaQueryWrapper<EvaluationRun>()
                .select(EvaluationRun::getRunId)
                .eq(EvaluationRun::getIntentKey, key.toString())
                .eq(EvaluationRun::getPlanDigest, digest))).map(EvaluationRun::getRunId);
    }

    /**
     * 读取批次状态和计划，未找到时为空。
     *
     * <p>从数据库直接取毫秒时间戳，避免 JVM 默认时区影响详情。</p>
     *
     * @param id 评测批次编号
     * @return 批次状态和计划，未找到时为空
     */
    public Optional<RunInfo> find(UUID id) {
        if (!visible(id.toString())) return Optional.empty();
        return db.query("""
                SELECT run_id, UNIX_TIMESTAMP(created_at)*1000 AS epoch_ms, status, plan, plan_digest
                FROM aqp_run WHERE run_id=?
                """, (rs, row) -> new RunInfo(rs.getString("run_id"),
                Instant.ofEpochMilli(rs.getLong("epoch_ms")).toString(), rs.getString("status"),
                PlanCodec.decode(rs.getString("plan"), RunPlan.class), rs.getString("plan_digest")),
                id.toString()).stream().findFirst();
    }

    /**
     * 列出最近 50 个批次，以首题问题作为预览，统计批次下所有状态的试次数。
     *
     * @return 最近批次的摘要
     */
    public List<RunSummary> recent() {
        return db.query("""
                SELECT run_id AS id, status, UNIX_TIMESTAMP(created_at)*1000 AS created,
                    JSON_UNQUOTE(JSON_EXTRACT(plan,'$.build')) AS build,
                    JSON_UNQUOTE(JSON_EXTRACT(plan,'$.request.items[0].spec.question')) AS question,
                    (SELECT COUNT(*) FROM aqp_trial WHERE aqp_trial.run_id=r.run_id) AS total
                FROM aqp_run r WHERE (COALESCE(plan->>'$.environment.policy','')='aics-criteria-v1/aics-metrics-v1')=?
                ORDER BY created_at DESC,run_id LIMIT 50
                """, (rs, row) -> new RunSummary(rs.getString("id"), rs.getString("status"),
                rs.getLong("created"), rs.getString("build"), rs.getString("question"), rs.getInt("total")),customerMode());
    }

    /** 领取和巡检使用同一条件，只有活跃副本可证明冻结配置仍可执行。 */
    public static final String WORKER_MATCH="""
            w.expires_at>NOW(3) AND w.agent_port=r.plan->>'$.agentPort' AND w.build_ref=r.plan->>'$.build'
            AND w.manifest_digest=SHA2(r.plan->>'$.environment.agent',256)
            AND ((r.plan->>'$.environment.judge'='' AND w.rule_binding=r.plan->>'$.environment.binding')
              OR (r.plan->>'$.environment.judge'<>'' AND BINARY w.judge_version=r.plan->>'$.environment.judge'
                AND w.gold_binding=r.plan->>'$.environment.binding'))
            """;

    /**
     * 锁定当前执行器可领取的批次编号，无候选时为空。
     *
     * <p>默认任务核对构建与端口。已选版本和双版本任务允许不同部署，由执行器在提问前复核。所有任务都要匹配判分版本。</p>
     *
     * @param target 执行器绑定的评测目标
     * @param workerKey 客服执行器启动编号，普通协议为空
     * @param judgeVersion 执行器支持的判分版本
     * @return 当前执行器可领取的批次编号，无候选时为空
     */
    public Optional<String> lockNext(RunTarget target, String judgeVersion,String workerKey) {
        // 排除已有运行中试次的批次，再跳过其他实例持锁的行，同一批次不会并发向目标发起两次请求。
        return db.queryForList("""
                SELECT run_id FROM aqp_run r WHERE status IN ('QUEUED','RUNNING')
                  AND ((plan->>'$.build'=? AND plan->>'$.agentPort'=?)
                        OR plan->>'$.comparison.id' IS NOT NULL OR plan->>'$.request.versionId' IS NOT NULL)
                  AND plan->>'$.grader' IN (?,?)
                  AND IF(COALESCE(r.plan->>'$.environment.policy','')='aics-criteria-v1/aics-metrics-v1',
                      EXISTS (SELECT 1 FROM aqp_eval_worker w WHERE w.worker_key=? AND
                """+WORKER_MATCH+"""
                      ) AND EXISTS (SELECT 1 FROM aqp_eval_target t WHERE t.enabled=1 AND t.port=r.plan->>'$.agentPort'),
                      ? IS NULL)
                  AND NOT EXISTS (SELECT 1 FROM aqp_trial t WHERE t.run_id=r.run_id AND t.status='RUNNING')
                ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED
                """, String.class, target.build(), String.valueOf(target.agentPort()), target.grader(), judgeVersion,workerKey,workerKey)
                .stream().findFirst();
    }

    /**
     * 读取冻结的执行目标，包含默认端口任务。
     *
     * <p>只读取部署元数据，避免每个试次重复反序列化大题集。</p>
     *
     * @param id 评测批次编号
     * @return 冻结的执行目标，包含默认端口任务
     */
    public com.ai.aqp.service.ExecutionService.Branch branch(String id) {
        return db.query("""
                SELECT plan->>'$.agentPort',plan->>'$.build',plan->'$.environment'
                FROM aqp_run WHERE run_id=?
                """,(r,n)->new com.ai.aqp.service.ExecutionService.Branch(r.getInt(1),r.getString(2),
                PlanCodec.decode(r.getString(3),RunPlan.Environment.class)),id).stream().findFirst().orElse(null);
    }

    /**
     * 返回取消操作要处理的批次。配对实验统一按基线、候选排序，便于调用方依序加锁，普通批次只返回自身。
     *
     * @param run 评测批次编号
     * @return 需要一起取消的批次编号列表
     */
    public List<String> cancellationScope(String run) {
        return db.query("SELECT base_run,next_run FROM aqp_duel WHERE base_run=? OR next_run=?",
                (r,n)->List.of(r.getString(1),r.getString(2)),run,run).stream().findFirst().orElse(List.of(run));
    }

    /**
     * 追溯当前批次的失败处理范围。
     *
     * <p>沿批次父链识别多次复现。正式修复只继承试次来源，不继承批次父链，仍执行正式阻断。</p>
     *
     * @param run 评测批次编号
     * @return EXPERIMENT 表示原对比实验，REPEAT 表示实验复现，FORMAL 表示需要正式处理的失败
     */
    public String failureScope(String run) {
        // 对比计划先看实验定义是否引用父实验。普通计划再沿批次父链查找实验来源，单独继承试次来源不会触发复现分类。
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
                FROM aqp_run r LEFT JOIN aqp_duel d ON d.duel_id=r.plan->>'$.comparison.id'
                WHERE r.run_id=?
                """,String.class,run,run);
    }

    /**
     * 将批次置为执行中。
     *
     * @param id 评测批次编号
     */
    public void start(String id) {
        db.update("UPDATE aqp_run SET status='RUNNING',eval_block_reason=NULL,eval_blocked_at=NULL WHERE run_id=?", id);
    }

    /**
     * 锁定批次并读取当前批次状态。
     *
     * @param id 评测批次编号
     * @return 当前批次状态
     */
    public String lockStatus(String id) {
        return db.queryForObject("SELECT status FROM aqp_run WHERE run_id=? FOR UPDATE", String.class, id);
    }

    /**
     * 申请停止后续派发。
     *
     * <p>一次性关停派发，终态或已取消中的批次不重复修改。</p>
     *
     * @param id 评测批次编号
     * @return 是否首次进入取消流程
     */
    public boolean beginCancel(String id) {
        return db.update("""
                UPDATE aqp_run SET status='CANCELLING' WHERE run_id=? AND status IN ('QUEUED','RUNNING')
                """, id) == 1;
    }

    /**
     * 在无待处理任务时将批次更新到最终状态。
     *
     * <p>最后一条在途请求收尾后才可进入终态。调用者须先持有批次锁。</p>
     *
     * @param id 评测批次编号
     * @param cancelling 批次是否正在取消
     */
    public void closeIfIdle(String id, boolean cancelling) {
        db.update("""
                UPDATE aqp_run SET status=? WHERE run_id=? AND NOT EXISTS
                (SELECT 1 FROM aqp_trial WHERE run_id=? AND status IN ('QUEUED','RUNNING'))
                """, cancelling ? "CANCELLED" : "DONE", id, id);
    }
}
