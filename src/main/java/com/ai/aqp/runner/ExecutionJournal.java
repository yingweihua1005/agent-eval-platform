package com.ai.aqp.runner;

import com.ai.aqp.client.AgentReply;
import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.*;
import com.ai.aqp.repository.*;
import com.ai.aqp.service.ExecutionService;
import com.ai.aqp.service.ExecutionService.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static com.ai.aqp.exception.EvaluationException.*;

/**
 * 由执行器在外部调用前后分别提交短事务。领取凭证限定写回归属，已派发而无回执的任务禁止自动重发。
 */
@Service
@RequiredArgsConstructor
public class ExecutionJournal {
    private final com.ai.aqp.grader.JudgePolicies policies;
    private final StandardRepository standards;
    private final JdbcTemplate db;
    private final ExecutionService executions;
    private final AicsBindingRepository bindings;
    private final com.ai.aqp.service.RunPlanner planner;
    private final TrialRepository trials;
    private final RunRepository runs;
    private final QualityRepository quality;
    private final com.ai.aqp.codec.AicsArchive archive;
    /** 整体时限包含预检、问答和评分，过期由下一次调度接管。 */
    @Value("${AQP_EXECUTION_SECONDS:150}") private int seconds;

    /**
     * 一次独占处理所需要的现场。
     * @param owner 领取凭证，接管后旧凭证失效
     * @param task 试次和冻结的判据
     * @param kind 首判或重判
     * @param stage 本次处理起点
     * @param reply 已持久化的回答，没有时为空
     */
    public record Work(String owner,Task task,String kind,String stage,AgentReply reply) {}

    /**
     * 以冻结的策略版本选择时钟，禁止从当前部署推测旧试次所属协议。
     * @param task 原始试次
     * @return 是否使用客服协议
     */
    public static boolean aics(Task task) {
        return task.branch()!=null && task.branch().environment()!=null
                && "aics-criteria-v1/aics-metrics-v1".equals(task.branch().environment().policy());
    }

    /**
     * 首次领取时将旧字段用作当前阶段的写入期限，原执行期限另行保留。
     * @param owner 本次领取凭证
     */
    private void initialize(String owner) {
        db.update("""
            UPDATE aqp_execution_attempt SET execution_deadline=deadline,owner_version=1,
            lease_until=LEAST(deadline,TIMESTAMPADD(SECOND,15,NOW(3))) WHERE owner_key=?
            """,owner);
    }

    /**
     * 仅持有者能续期，过期不复活。
     * @param work 当前尝试
     * @return 是否仍有写入权
     */
    public boolean renew(Work work) {
        return db.update("""
            UPDATE aqp_execution_attempt SET lease_until=LEAST(deadline,TIMESTAMPADD(SECOND,15,NOW(3)))
            WHERE owner_key=? AND lease_until>NOW(3) AND finished_at IS NULL AND deadline>NOW(3)
            """,work.owner())==1;
    }

    /**
     * 丢失提交响应与崩溃共用一个核账窗口。恢复者再次失权只能收口。
     * @param w 持有者
     * @return 是否抢到唯一只读核账资格
     */
    public boolean reconcile(Work w) {
        return db.update("""
            UPDATE aqp_execution_attempt SET stage='RECONCILING',recovery_count=1,
            recovery_deadline=TIMESTAMPADD(SECOND,30,NOW(3)), deadline=TIMESTAMPADD(SECOND,30,NOW(3))
            WHERE owner_key=? AND stage='AGENT' AND recovery_count=0 AND lease_until>NOW(3)
            AND execution_deadline IS NOT NULL AND finished_at IS NULL
            """,w.owner())==1;
    }

    /**
     * 保存最小投影和原件的关联摘要，核账不保留第二份答复。
     * @param w 已登记裁判派发的持有者
     * @param reply 原答及签名
     * @return 仍持有执行资格且审计已写入
     */
    private boolean projection(Work w,AgentReply reply) {
        String original=com.ai.aqp.codec.EvaluationWire.digest(reply.aicsProof().path("receipt").asText());
        String projected=com.ai.aqp.codec.EvaluationWire.digest(com.ai.aqp.grader.ModelJudge.projection(
                w.task().spec().question(),reply.answer(),"",w.task().spec().gold(),""));
        return db.update("""
            UPDATE aqp_execution_attempt SET source_digest=?,projection_digest=?,projection_policy='aics-safe-v1'
            WHERE owner_key=? AND stage='JUDGING' AND lease_until>NOW(3)
              AND execution_deadline>NOW(3) AND deadline>NOW(3)
            """,original,projected,w.owner())==1;
    }

    /** @return 当前时间起的整体执行时限，单位秒 */
    private int duration() { return Math.clamp(seconds,5,600); }

    /**
     * 先接管过期现场，再从原批次队列领取。领取与登记同事务，崩溃不会留下无主试次。
     * @return 本轮独占任务，空队列或问答额度耗尽时为空
     */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Optional<Work> claim() {
        String owner=UUID.randomUUID().toString();
        var lost=db.query("""
            SELECT a.id,a.trial_id,a.kind,a.stage,a.reply,t.run_id,a.execution_deadline>NOW(3) AS in_budget
            FROM aqp_execution_attempt a JOIN aqp_trial t ON t.trial_id=a.trial_id
            JOIN aqp_run r ON r.run_id=t.run_id
            WHERE a.finished_at IS NULL AND (a.deadline<=NOW(3) OR a.lease_until<=NOW(3))
            AND IF(a.execution_deadline IS NULL, ? IS NULL, ? IS NOT NULL)
            AND (a.execution_deadline IS NULL OR a.stage NOT IN ('CLAIMED','AGENT','ANSWERED')
                OR a.execution_deadline<=TIMESTAMPADD(SECOND,-30,NOW(3))
                OR EXISTS(SELECT 1 FROM aqp_eval_worker w WHERE w.worker_key=? AND
            """+RunRepository.WORKER_MATCH+"""
                ))
            ORDER BY a.deadline LIMIT 1 FOR UPDATE OF a SKIP LOCKED
            """,(rs,n)->{
                String run=rs.getString("run_id"),trial=rs.getString("trial_id"),body=rs.getString("reply");
                var item=trials.find(UUID.fromString(trial)).orElseThrow().item();
                var task=new Task(new ExecutionId(run,trial),item.spec(),runs.branch(run));
                AgentReply reply=null;
                // 只读恢复在事务外重新授权后才读取客服密文。
                if (!aics(task) && body!=null && !"SCORED".equals(rs.getString("stage"))) {
                    reply=PlanCodec.decode(body,AgentReply.class);
                }
                String stage=rs.getString("stage");
                if (aics(task)) stage=AicsRecovery.takeover(stage,rs.getBoolean("in_budget"));
                return Map.entry(rs.getLong("id"),new Work(owner,task,rs.getString("kind"),stage,reply));
            },planner.workerKey(),planner.workerKey(),planner.workerKey());
        if(!lost.isEmpty()){
            var entry=lost.getFirst();
            var prior=entry.getValue();
            if (aics(prior.task())) {
                // 接管仅获得收口或单次核账权限，不改变原收费期限。
                String stage=prior.stage();
                // 恢复者再次失权只给本地终结宽限，原恢复截止不变。未发题不得获得额外预算。
                db.update("""
                    UPDATE aqp_execution_attempt SET owner_key=?,owner_version=owner_version+1,
                    deadline=IF(? AND execution_deadline>NOW(3),execution_deadline,
                        TIMESTAMPADD(SECOND,30,NOW(3))),
                    lease_until=LEAST(deadline,TIMESTAMPADD(SECOND,15,NOW(3))) WHERE id=?
                    """,owner,AicsRecovery.keepExecutionDeadline(stage),entry.getKey());
                if ("LOOKUP".equals(stage) && !reconcile(prior)) stage="RECONCILING";
                return Optional.of(new Work(owner,prior.task(),prior.kind(),stage,prior.reply()));
            }
            db.update("UPDATE aqp_execution_attempt SET owner_key=?,deadline=TIMESTAMPADD(SECOND,?,NOW(3)) WHERE id=?",
                    owner,duration(),entry.getKey());
            return Optional.of(entry.getValue());
        }
        // 已经没有额度时保留排队状态，次日或上调额度后继续，避免大量批次被误判为失败。
        if(!available(false,false))return Optional.empty();
        return executions.claim().map(task->{
            String trial=task.id().trialId();
            db.update("""
                INSERT INTO aqp_execution_attempt(intent_key,kind,trial_id,actor,owner_key,stage,deadline)
                SELECT ?,'RUN',?,created_by,?,'CLAIMED',TIMESTAMPADD(SECOND,?,NOW(3)) FROM aqp_run WHERE run_id=?
                """,trial,trial,owner,duration(),task.id().runId());
            if (aics(task)) initialize(owner);
            return new Work(owner,task,"RUN","CLAIMED",null);
        });
    }

    /**
     * 先锁定原试次再登记重判。相同操作只接收一次，不同操作也不能并发重判同一试次。
     * @param trial 原试次编号
     * @param key 调用方的操作编号
     * @param actor 实际申请人
     * @return 新领取的重判，重复操作返回空
     * @throws com.ai.aqp.exception.EvaluationException 编号冲突、尚未核账或原答不可判
     */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Optional<Work> regrade(UUID trial,UUID key,String actor){
        // 与管理员发布共用项目锁，避免就绪校验与登记之间发生版本切换。
        db.queryForObject("SELECT id FROM aqp_project FOR UPDATE",Long.class);
        String id=trial.toString(),intent=key.toString();
        var rows=db.queryForList("SELECT run_id FROM aqp_trial WHERE trial_id=? FOR UPDATE",String.class,id);
        if(rows.isEmpty())throw missing();
        var prior=db.queryForList("""
            SELECT IF(BINARY actor=?,trial_id,'') FROM aqp_execution_attempt WHERE kind='REGRADE' AND intent_key=?
            UNION SELECT IF(BINARY actor=?,trial_id,'') FROM aqp_regrade WHERE intent_key=?
            """,String.class,actor,intent,actor,intent);
        if(!prior.isEmpty()){
            if(!prior.equals(List.of(id)))throw conflict("操作编号已用于其他试次");
            return Optional.empty();
        }
        if(db.queryForObject("""
            SELECT COUNT(*) FROM aqp_execution_attempt WHERE trial_id=?
            AND (finished_at IS NULL OR (stage='VERIFY' AND checked_by IS NULL))
            """,Integer.class,id)>0)throw conflict("存在进行中或待核实的调用，请先在运行保障中核账");
        var detail=trials.find(trial).orElseThrow();
        var r=detail.result();
        var task=new Task(new ExecutionId(rows.getFirst(),id),detail.item().spec(),runs.branch(rows.getFirst()));
        if (aics(task)!=planner.aics()) throw conflict("协议不匹配");
        // V15 起优先使用评分前的原始证据。旧数据只允许沿用原记录已确认的判据。
        var saved=db.queryForList("""
            SELECT reply FROM aqp_execution_attempt WHERE kind='RUN' AND trial_id=? AND reply IS NOT NULL
              AND (execution_deadline IS NULL OR proof_until>UTC_TIMESTAMP(3))
              AND (problem IS NULL OR problem LIKE 'JUDGE%' OR problem='SCORING')
            """,String.class,id);
        if (!AicsRecovery.hasSource(aics(task),r,!saved.isEmpty())) throw invalid("缺少有效原答或执行证据");
        if(saved.isEmpty() && r.checks().isEmpty() && r.review()==null && r.assessment()==null)
            throw invalid("原答归属未核实或缺少判据");
        var reply=saved.isEmpty()?new AgentReply(r.answer(),r.trace(),null,true,r.review()==null?"":r.review().evidence()):
                aics(task)?archive.open(id,saved.getFirst()):PlanCodec.decode(saved.getFirst(),AgentReply.class);
        if(!reply.verified() || reply.error()!=null)throw invalid("原答归属未核实");
        if(detail.item().spec().gold()!=null && !policies.ready())throw conflict("裁判暂停或未配置");
        if (aics(task)) planner.customer().facts(task,reply);
        String owner=UUID.randomUUID().toString();
        db.update("""
            INSERT INTO aqp_execution_attempt(intent_key,kind,trial_id,actor,owner_key,stage,reply,deadline)
            VALUES (?,'REGRADE',?,?,?,'ANSWERED',?,TIMESTAMPADD(SECOND,?,NOW(3)))
            """,intent,id,actor,owner,aics(task)?null:PlanCodec.encode(reply),duration());
        if (aics(task)) {
            initialize(owner);
            db.update("""
                UPDATE aqp_execution_attempt a JOIN aqp_execution_attempt b ON b.trial_id=a.trial_id AND b.kind='RUN'
                SET a.proof_until=b.proof_until,a.judge_binding=? WHERE a.owner_key=?
                """,task.spec().gold()==null?null:planner.judgeBinding(),owner);
        }
        return Optional.of(new Work(owner,task,"REGRADE","ANSWERED",reply));
    }

    /**
     * 以数据库自然日统计登记次数；串行检查与派发登记必须在同一读已提交事务内完成。
     * @param judge 是否使用裁判额度
     * @param lock 真正发起调用时锁住项目，空闲轮询不加锁
     * @return 当日是否尚有可用次数
     */
    private boolean available(boolean judge,boolean lock){
        String col=judge?"judge_at":"agent_at";
        int limit=db.queryForObject("SELECT "+(judge?"daily_judge":"daily_agent")+" FROM aqp_project"+(lock?" FOR UPDATE":""),Integer.class);
        return db.queryForObject("SELECT COUNT(*) FROM aqp_execution_attempt WHERE "+col+">=CURRENT_DATE",Integer.class)<limit;
    }

    /**
     * 在联网前取得一次性派发资格。重启时不会再次派发处于 AGENT 或 JUDGING 的调用。
     * @param w 当前领取的任务
     * @param judge 是否调用裁判
     * @return 剩余秒数，零表示无额度，-1 表示已失去领取权或超时，-2 表示题目已停用或过期
     */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public int dispatch(Work w,boolean judge){
        return dispatch(w,judge,w.reply());
    }

    /**
     * 付费意图与原件、投影摘要在同一事务提交。事务失败不能启动网络请求。
     * @param w 领取现场
     * @param judge 是否派发裁判
     * @param reply 已核验原答
     * @return 可用秒数或拒绝码
     */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public int dispatch(Work w,boolean judge,AgentReply reply){
        if(aics(w.task()) && judge) {
            var item=trials.find(UUID.fromString(w.task().id().trialId())).orElseThrow().item();
            if (item.caseId()==null || !standards.approved(item,true)) return -2;
            if ("REGRADE".equals(w.kind()) && db.queryForObject("""
                    SELECT COUNT(*) FROM aqp_execution_attempt WHERE owner_key=? AND judge_binding=?
                    """,Integer.class,w.owner(),planner.judgeBinding())!=1) return -2;
        }
        if(!available(judge,true))return 0;
        // 额度检查已取得额度行锁。排队期间可能撤销标准或到期，派发前再次核对；
        // 已发出的问答只保留本次证据，不因后续停用而丢弃原答或阻止历史重判。
        if(!judge){
            var item=trials.find(UUID.fromString(w.task().id().trialId())).orElseThrow().item();
            if(item.caseId()!=null && standards.expired(item,true))return -2;
            if (aics(w.task()) && !bindings.replayAllowed(w.task())) return -2;
        }
        int changed=db.update(judge?"""
            UPDATE aqp_execution_attempt SET stage='JUDGING',judge_at=NOW(3)
            WHERE owner_key=? AND stage='ANSWERED' AND deadline>NOW(3)
            AND (execution_deadline IS NULL OR proof_until>UTC_TIMESTAMP(3))
            AND (execution_deadline IS NULL OR (lease_until>NOW(3) AND execution_deadline>TIMESTAMPADD(SECOND,2,NOW(3))))
            """:"""
            UPDATE aqp_execution_attempt SET stage='AGENT',agent_at=NOW(3)
            WHERE owner_key=? AND stage='CLAIMED' AND deadline>NOW(3)
            AND (execution_deadline IS NULL OR (execution_deadline>NOW(3) AND lease_until>NOW(3)))
            """,w.owner());
        if(changed!=1)return -1;
        if (!judge && aics(w.task())) bindings.prepare(w.task());
        if (judge && aics(w.task()) && !projection(w,reply)) throw conflict("裁判投影登记失败");
        return db.queryForObject("SELECT GREATEST(1,TIMESTAMPDIFF(SECOND,NOW(3),LEAST(deadline,COALESCE(execution_deadline,deadline)))) FROM aqp_execution_attempt WHERE owner_key=?",
                Integer.class,w.owner());
    }

    /**
     * 接管者仅能在授权复核后读取首次原件。重判不产生密文副本。
     * @param w 当前领取现场
     * @return 尚未过期的原件
     */
    public AgentReply restore(Work w) {
        var rows=db.queryForList("""
            SELECT b.reply FROM aqp_execution_attempt a JOIN aqp_execution_attempt b
              ON a.trial_id=b.trial_id AND b.kind='RUN'
            WHERE a.owner_key=? AND a.stage='ANSWERED' AND a.lease_until>NOW(3) AND a.finished_at IS NULL
              AND b.proof_until>UTC_TIMESTAMP(3) AND b.reply IS NOT NULL
            """,String.class,w.owner());
        if (rows.size()!=1) throw conflict("原答不可恢复");
        return archive.open(w.task().id().trialId(),rows.getFirst());
    }

    /**
     * 保存原始响应，只有已完成这次写入才能继续收费评分。
     * @param w 首判任务
     * @param reply 实际响应，含知识证据
     * @return 是否仍持有该任务
     */
    @Transactional
    public boolean answered(Work w,AgentReply reply){
        var usage=reply.trace()==null?null:reply.trace().usage();
        Long tokens=usage!=null && usage.input()!=null && usage.output()!=null && usage.calls()==usage.reported()
                ?usage.input()+usage.output():null;
        String stored=aics(w.task())?archive.seal(w.task().id().trialId(),reply):PlanCodec.encode(reply);
        if (aics(w.task()) && reply.aicsProof()!=null) {
            var facts=PlanCodec.decode(reply.aicsProof().get("receipt").textValue(),com.fasterxml.jackson.databind.JsonNode.class);
            var until=java.time.LocalDateTime.ofInstant(java.time.Instant.parse(facts.get("expiresAt").asText()),
                    java.time.ZoneOffset.UTC);
            boolean changed=db.update("""
                UPDATE aqp_execution_attempt SET stage='ANSWERED',reply=?,proof_until=?,agent_tokens=?,
                deadline=IF(execution_deadline>NOW(3),execution_deadline,deadline),
                lease_until=LEAST(deadline,TIMESTAMPADD(SECOND,15,NOW(3)))
                WHERE owner_key=? AND stage IN ('AGENT','RECONCILING') AND deadline>NOW(3)
                AND lease_until>NOW(3) AND finished_at IS NULL
                """,stored,until,tokens,w.owner())==1;
            if (changed) bindings.verified(w.task().id().trialId(),until);
            return changed;
        }
        return db.update("""
            UPDATE aqp_execution_attempt SET stage='ANSWERED',reply=?,agent_tokens=?
            WHERE owner_key=? AND stage IN ('AGENT','RECONCILING') AND deadline>NOW(3)
            AND (lease_until IS NULL OR lease_until>NOW(3))
            """,stored,tokens,w.owner())==1;
    }

    /**
     * 先单独提交裁判响应和账单，报告汇总失败时只重做写回。
     * @param w 当前任务
     * @param r 评分结果，错误时也保留已收到的原答
     * @param problem 失败环节，后缀 UNKNOWN 表示外部请求结果未知
     * @return 是否可以继续汇总
     */
    public boolean scored(Work w,TrialResult r,String problem){
        // 原答只留在受控 reply。报告、重判和历史导出不复制问答或裁判自由文本。
        if (aics(w.task())) {
            var review=r.review()==null?null:r.review().withoutContent();
            r=new TrialResult(r.verdict(),review==null?r.reason():"行为判分 "+r.verdict(),
                    null,r.trace(),r.checks(),review,r.assessment());
        }
        var bill=r.review()==null?null:r.review().billing();
        String message=problem==null?null:r.review()!=null?r.review().rationale():r.reason();
        // 任务过期即失去回写权，即使接管器还未更新 owner_key 也不能发布迟到判分。
        return db.update("""
            UPDATE aqp_execution_attempt SET stage='SCORED',scored=?,problem=?,reason=LEFT(?,500),judge_tokens=?
            WHERE owner_key=? AND finished_at IS NULL AND stage<>'SCORED' AND deadline>NOW(3)
            AND (lease_until IS NULL OR lease_until>NOW(3))
            """,PlanCodec.encode(r),problem,message,bill==null?null:bill.input()+bill.output(),w.owner())==1;
    }

    /**
     * 一次性发布首判或追加重判，汇总与终态同事务，迟到响应按领取凭证拒绝。
     * @param w 准备发布的任务
     * @return 首判首次写回时返回其结果和耗时，重判或重复写回为空
     */
    @Transactional
    public Optional<Map.Entry<TrialResult,Long>> publish(Work w){
        var rows=db.queryForList("""
            SELECT id,scored,TIMESTAMPDIFF(MICROSECOND,started_at,NOW(3)) DIV 1000 AS elapsed
            FROM aqp_execution_attempt WHERE owner_key=? AND stage='SCORED'
              AND (lease_until IS NULL OR lease_until>NOW(3)) FOR UPDATE
            """,w.owner());
        if(rows.isEmpty())return Optional.empty();
        var row=rows.getFirst();
        var r=PlanCodec.decode(row.get("scored").toString(),TrialResult.class);
        long elapsed=((Number)row.get("elapsed")).longValue();
        boolean initial="RUN".equals(w.kind());
        if(initial){
            if(!executions.finish(w.task().id(),r,elapsed))throw conflict("试次状态已更新，请核对占用记录");
            // 已明确未受理的占位仅用于在途核账。发布失败事实后不留下空执行绑定。
            if (aics(w.task())) db.update("""
                DELETE FROM aqp_agent_binding WHERE trial_id=? AND acceptance='NOT_ACCEPTED'
                  AND turn_ref IS NULL AND session_ref IS NULL AND execution_ref IS NULL
                """,w.task().id().trialId());
        }else{
            db.update("""
                INSERT INTO aqp_regrade(trial_id,intent_key,actor,result)
                SELECT trial_id,intent_key,actor,scored FROM aqp_execution_attempt WHERE id=?
                """,row.get("id"));
        }
        db.update("""
            UPDATE aqp_execution_attempt SET stage=CASE WHEN problem IS NULL THEN 'DONE'
                WHEN RIGHT(problem,7)='UNKNOWN' THEN 'VERIFY' ELSE 'FAILED' END,
                scored=NULL,reply=IF(kind='REGRADE',NULL,reply),finished_at=NOW(3) WHERE id=?
            """,row.get("id"));
        return initial?Optional.of(Map.entry(r,elapsed)):Optional.empty();
    }

    /**
     * 在线质检与离线共用裁判额度，只有真正领取样本时才记一次。
     * @return 样本与本轮领取凭证，空表示暂无样本或今日额度已满
     */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Optional<Map.Entry<OnlineSample,String>> online(){
        if(db.queryForObject("SELECT EXISTS(SELECT 1 FROM aqp_sample WHERE status IN ('RUNNING','QUEUED'))",Integer.class)==0)
            return Optional.empty();
        db.update("""
            UPDATE aqp_execution_attempt SET stage='VERIFY',problem='JUDGE_UNKNOWN',reason='在线裁判未取得回执',finished_at=NOW(3)
            WHERE kind='ONLINE' AND stage='JUDGING' AND deadline<=NOW(3)
            """);
        db.update("""
            UPDATE aqp_sample SET status='ERROR' WHERE status='RUNNING'
              AND started_at<NOW(3)-INTERVAL 90 SECOND
            """);
        if(!available(true,true) || !policies.ready())return Optional.empty();
        return quality.claim().map(s->{
            String key=UUID.randomUUID().toString();
            db.update("""
                INSERT INTO aqp_execution_attempt(intent_key,kind,turn_id,owner_key,stage,deadline,judge_at)
                VALUES (?,'ONLINE',?,?,'JUDGING',TIMESTAMPADD(SECOND,90,NOW(3)),NOW(3))
                """,key,s.turnId(),key);
            return Map.entry(s,key);
        });
    }

    /**
     * 在线评分与用量共同提交，迟到响应不能覆盖新的评分。
     * @param key 领取凭证
     * @param turn 会话轮次
     * @param review 实际裁判结果
     */
    @Transactional
    public void onlineResult(String key,String turn,Review review){
        var bill=review.billing();
        boolean error="ERROR".equals(review.verdict());
        boolean unknown=error && com.ai.aqp.grader.ModelJudge.uncertain(review);
        if(db.update("""
            UPDATE aqp_execution_attempt SET stage=?,problem=?,reason=?,judge_tokens=?,finished_at=NOW(3)
            WHERE owner_key=? AND stage='JUDGING' AND kind='ONLINE' AND deadline>NOW(3)
            """,unknown?"VERIFY":error?"FAILED":"DONE",unknown?"JUDGE_UNKNOWN":error?"JUDGE":null,
                error?review.rationale():null,bill==null?null:bill.input()+bill.output(),key)==1)
            quality.finish(turn,review);
    }
}
