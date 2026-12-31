package com.ai.aqp.repository;

import com.ai.aqp.codec.EvaluationWire;
import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.service.ExecutionService.Task;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import static com.ai.aqp.exception.EvaluationException.conflict;

/** 绑定表只持有独立查询到的引用，回执、答复和凭据不入表。 */
@Repository
@RequiredArgsConstructor
public class AicsBindingRepository {
    private final JdbcTemplate db;
    /** 备份恢复、清理延迟也必须按原始到期时间处理。 */
    private static final String LIVE_SOURCE="""
            b.verification_state='VERIFIED' AND b.acceptance='ACCEPTED' AND b.execution_ref IS NOT NULL
            AND b.expires_at>UTC_TIMESTAMP(3) AND a.proof_until>UTC_TIMESTAMP(3) AND a.reply IS NOT NULL
            AND a.finished_at IS NOT NULL AND (a.stage<>'VERIFY' OR a.checked_by IS NOT NULL)
            """;

    /**
     * 按原始试次选择拒绝过期、缺绑定和缺原件的重放。
     * @param sources 指定来源，空表示整批
     * @param stale 不可使用的试次编号
     * @return 是否命中失效来源
     */
    static boolean expiredSource(java.util.List<java.util.UUID> sources,java.util.Set<String> stale) {
        return sources.isEmpty()?!stale.isEmpty():sources.stream().map(java.util.UUID::toString).anyMatch(stale::contains);
    }

    /**
     * 预检与正式提交都重新检查所选集合，不能依赖清理作业是否执行。
     * @param request 已指定父批次的重跑请求
     * @throws com.ai.aqp.exception.EvaluationException 选中失效来源
     */
    public void requireLiveSources(com.ai.aqp.dto.RunRequest request) {
        var stale=db.queryForList("""
            SELECT t.trial_id FROM aqp_trial t WHERE t.run_id=? AND NOT EXISTS(
                SELECT 1 FROM aqp_agent_binding b JOIN aqp_execution_attempt a ON a.trial_id=b.trial_id AND a.kind='RUN'
                WHERE b.trial_id=t.trial_id AND b.run_id=t.run_id AND
            """+LIVE_SOURCE+")",String.class,request.parentId().toString());
        if (expiredSource(request.sourceTrials(),new java.util.HashSet<>(stale)))
            throw conflict("选中来源缺少有效绑定或原件、已过期或待核账，禁止重放");
    }

    /**
     * 队列等待期间原件可能过期，派发事务按直接父试次再次验证。
     * @param task 当前待派发试次
     * @return 无父批次，或父试次仍符合重放要求
     */
    public boolean replayAllowed(Task task) {
        return db.queryForObject("""
            SELECT COUNT(*) FROM aqp_run r WHERE r.run_id=? AND (r.parent_id IS NULL OR EXISTS(
                SELECT 1 FROM aqp_lineage l JOIN aqp_agent_binding b ON b.trial_id=l.parent_trial
                JOIN aqp_execution_attempt a ON a.trial_id=b.trial_id AND a.kind='RUN'
                WHERE l.trial_id=? AND b.run_id=r.parent_id AND
            """+LIVE_SOURCE+"))",Integer.class,task.id().runId(),task.id().trialId())==1;
    }
    /** 仅当前首次运行的有效持有者可追加事实。 */
    private static final String OWNER="""
             WHERE a.owner_key=? AND a.kind='RUN' AND a.finished_at IS NULL
               AND a.stage IN ('AGENT','RECONCILING') AND a.lease_until>NOW(3) AND a.deadline>NOW(3)
            """;

    /**
     * 随首次派发一起提交，失败须回滚派发。
     * @param task 冻结试次
     */
    public void prepare(Task task) {
        String snapshot=task.branch().environment().agent();
        var plan=PlanCodec.decode(snapshot,JsonNode.class);
        db.update("""
            INSERT INTO aqp_agent_binding(trial_id,run_id,project_key,target_key,principal_ref,grant_version,manifest_digest)
            VALUES (?,?,?,?,?,?,?)
            """,task.id().trialId(),task.id().runId(),plan.required("projectKey").textValue(),
                plan.required("targetKey").textValue(),plan.required("principalRef").textValue(),
                plan.required("grantVersion").longValue(),EvaluationWire.digest(snapshot));
    }

    /**
     * 保存提交阶段的受理证据，缺失响应保留未知。
     * @param owner 派发凭证
     * @param state 受理状态
     * @param reason 已归类的协议结果
     */
    public void acceptance(String owner,String state,String reason) {
        if (db.update("""
            UPDATE aqp_agent_binding b JOIN aqp_execution_attempt a ON a.trial_id=b.trial_id
            SET b.acceptance=?,b.reason=?
            """+OWNER+" AND b.acceptance='UNKNOWN'",state,reason,owner)!=1) throw conflict("受理写入失权");
    }

    /**
     * POST 确认的轮次和会话也参与后续 GET 核对。容量错误已确认受理时允许只有响应头。
     * @param owner 本次派发持有者
     * @param data 成功提交的业务响应
     * @return 有效持有者是否保存成功
     */
    public boolean submitted(String owner,JsonNode data) {
        if (!data.path("turnId").isTextual() || !data.path("sessionId").isTextual()
                || !data.path("replayed").isBoolean()) return false;
        String turn=data.get("turnId").asText(),session=data.get("sessionId").asText();
        if (!turn.matches("[1-9][0-9]{0,18}") || !session.matches("[1-9][0-9]{0,18}")) return false;
        return db.update("""
            UPDATE aqp_agent_binding b JOIN aqp_execution_attempt a ON a.trial_id=b.trial_id
            SET b.acceptance='ACCEPTED',b.turn_ref=?,b.session_ref=?,b.reason=?
            """+OWNER+" AND b.acceptance='UNKNOWN'",turn,session,
                data.get("replayed").booleanValue()?"REPLAYED":"ACCEPTED",owner)==1;
    }

    /**
     * 只接受首次引用或完全一致的重读，数据库唯一约束防止跨试次共用同一次执行。
     * @param owner 当前领取凭证
     * @param ref 按试次只读查询的引用
     * @param delivery 终帧观测状态
     * @return 是否已在持有权内绑定
     */
    public boolean bind(String owner,JsonNode ref,String delivery) {
        String turn=ref.path("turnId").asText(),session=ref.path("sessionId").asText(),exec=ref.path("executionId").asText();
        if (!ref.path("turnId").isTextual() || !ref.path("sessionId").isTextual()
                || !session.matches("[1-9][0-9]{0,18}") || !turn.matches("[1-9][0-9]{0,18}")
                || !exec.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) return false;
        try {
            return db.update("""
                UPDATE aqp_agent_binding b JOIN aqp_execution_attempt a ON a.trial_id=b.trial_id
                SET b.acceptance='ACCEPTED',b.turn_ref=?,b.session_ref=?,b.execution_ref=?,
                    b.delivery_state=IF(?='UNOBSERVED',b.delivery_state,?)
                """+OWNER+"""
                AND b.acceptance<>'NOT_ACCEPTED' AND b.trial_id=? AND b.run_id=? AND BINARY b.manifest_digest=?
                AND (b.turn_ref IS NULL OR (b.turn_ref=? AND b.session_ref=?))
                AND (b.execution_ref IS NULL OR b.execution_ref=?)
                """,turn,session,exec,delivery,delivery,owner,ref.path("trialId").textValue(),
                    ref.path("runId").textValue(),ref.path("manifestDigest").textValue(),turn,session,exec)==1;
        } catch (org.springframework.dao.DuplicateKeyException occupied) {
            return false;
        }
    }

    /**
     * 与原答在同一事务确认，不能仅凭回执新建绑定。
     * @param trial 试次
     * @param until 原始绝对到期时间
     */
    public void verified(String trial,LocalDateTime until) {
        if (db.update("""
            UPDATE aqp_agent_binding SET verification_state='VERIFIED',expires_at=?
            WHERE trial_id=? AND acceptance='ACCEPTED' AND execution_ref IS NOT NULL
              AND verification_state='PENDING' AND ?>UTC_TIMESTAMP(3)
            """,until,trial,until)!=1) throw conflict("客服执行引用缺失或过期");
    }

    /**
     * 每次读取按试次从独立控制库取证。
     * @param trial 原试次
     * @return 仍有效的绑定
     */
    public JsonNode reference(String trial) {
        String raw=db.queryForObject("""
            SELECT JSON_OBJECT('runId',run_id,'trialId',trial_id,'turnId',turn_ref,'sessionId',session_ref,
                   'executionId',execution_ref,'manifestDigest',manifest_digest)
            FROM aqp_agent_binding WHERE trial_id=? AND verification_state='VERIFIED' AND expires_at>UTC_TIMESTAMP(3)
            """,String.class,trial);
        return PlanCodec.decode(raw,JsonNode.class);
    }

    /**
     * 拒绝缺字段、数字替代字符串以及引用不一致。
     * @param ref 独立绑定
     * @param facts 签名事实
     * @return 六个字段均匹配
     */
    public static boolean matches(JsonNode ref,JsonNode facts) {
        for (String name:new String[]{"runId","trialId","turnId","sessionId","executionId","manifestDigest"}) {
            if (!ref.path(name).isTextual() || !ref.get(name).equals(facts.path(name))) return false;
        }
        return true;
    }
}
