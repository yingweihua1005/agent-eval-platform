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
    private final TrialRepository trials;
    private final RunRepository runs;
    private final QualityRepository quality;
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
            SELECT a.id,a.trial_id,a.kind,a.stage,a.reply,t.run_id
            FROM aqp_execution_attempt a JOIN aqp_trial t ON t.trial_id=a.trial_id
            WHERE a.finished_at IS NULL AND a.deadline<=NOW(3)
            ORDER BY a.deadline LIMIT 1 FOR UPDATE OF a SKIP LOCKED
            """,(rs,n)->{
                String run=rs.getString("run_id"),trial=rs.getString("trial_id"),body=rs.getString("reply");
                var item=trials.find(UUID.fromString(trial)).orElseThrow().item();
                return Map.entry(rs.getLong("id"),new Work(owner,new Task(new ExecutionId(run,trial),
                    item.spec(),runs.branch(run)),rs.getString("kind"),rs.getString("stage"),
                    body==null?null:PlanCodec.decode(body,AgentReply.class)));
            });
        if(!lost.isEmpty()){
            var entry=lost.getFirst();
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
            SELECT trial_id FROM aqp_execution_attempt WHERE kind='REGRADE' AND intent_key=?
            UNION SELECT trial_id FROM aqp_regrade WHERE intent_key=?
            """,String.class,intent,intent);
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
        if(r==null || r.answer()==null || r.trace()==null)throw invalid("缺少原答或执行证据");
        // V15 起优先使用评分前的原始证据。旧数据只允许沿用原记录已确认的判据。
        var saved=db.queryForList("""
            SELECT reply FROM aqp_execution_attempt WHERE kind='RUN' AND trial_id=? AND reply IS NOT NULL
              AND (problem IS NULL OR problem LIKE 'JUDGE%' OR problem='SCORING')
            """,String.class,id);
        if(saved.isEmpty() && r.checks().isEmpty() && r.review()==null && r.assessment()==null)
            throw invalid("原答归属未核实或缺少判据");
        var reply=saved.isEmpty()?new AgentReply(r.answer(),r.trace(),null,true,r.review()==null?"":r.review().evidence()):
                PlanCodec.decode(saved.getFirst(),AgentReply.class);
        if(!reply.verified() || reply.error()!=null)throw invalid("原答归属未核实");
        if(detail.item().spec().gold()!=null && !policies.ready())throw conflict("裁判暂停或未配置");
        var task=new Task(new ExecutionId(rows.getFirst(),id),detail.item().spec(),null);
        String owner=UUID.randomUUID().toString();
        db.update("""
            INSERT INTO aqp_execution_attempt(intent_key,kind,trial_id,actor,owner_key,stage,reply,deadline)
            VALUES (?,'REGRADE',?,?,?,'ANSWERED',?,TIMESTAMPADD(SECOND,?,NOW(3)))
            """,intent,id,actor,owner,PlanCodec.encode(reply),duration());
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
        if(!available(judge,true))return 0;
        // 额度检查已取得额度行锁。排队期间可能撤销标准或到期，派发前再次核对；
        // 已发出的问答只保留本次证据，不因后续停用而丢弃原答或阻止历史重判。
        if(!judge){
            var item=trials.find(UUID.fromString(w.task().id().trialId())).orElseThrow().item();
            if(item.caseId()!=null && standards.expired(item,true))return -2;
        }
        int changed=db.update(judge?"""
            UPDATE aqp_execution_attempt SET stage='JUDGING',judge_at=NOW(3)
            WHERE owner_key=? AND stage='ANSWERED' AND deadline>NOW(3)
            """:"""
            UPDATE aqp_execution_attempt SET stage='AGENT',agent_at=NOW(3)
            WHERE owner_key=? AND stage='CLAIMED' AND deadline>NOW(3)
            """,w.owner());
        if(changed!=1)return -1;
        return db.queryForObject("SELECT GREATEST(1,TIMESTAMPDIFF(SECOND,NOW(3),deadline)) FROM aqp_execution_attempt WHERE owner_key=?",
                Integer.class,w.owner());
    }

    /**
     * 保存原始响应，只有已完成这次写入才能继续收费评分。
     * @param w 首判任务
     * @param reply 实际响应，含知识证据
     * @return 是否仍持有该任务
     */
    public boolean answered(Work w,AgentReply reply){
        var usage=reply.trace()==null?null:reply.trace().usage();
        Long tokens=usage!=null && usage.input()!=null && usage.output()!=null && usage.calls()==usage.reported()
                ?usage.input()+usage.output():null;
        return db.update("""
            UPDATE aqp_execution_attempt SET stage='ANSWERED',reply=?,agent_tokens=?
            WHERE owner_key=? AND stage='AGENT' AND deadline>NOW(3)
            """,PlanCodec.encode(reply),tokens,w.owner())==1;
    }

    /**
     * 先单独提交裁判响应和账单，报告汇总失败时只重做写回。
     * @param w 当前任务
     * @param r 评分结果，错误时也保留已收到的原答
     * @param problem 失败环节，后缀 UNKNOWN 表示外部请求结果未知
     * @return 是否可以继续汇总
     */
    public boolean scored(Work w,TrialResult r,String problem){
        var bill=r.review()==null?null:r.review().billing();
        String message=problem==null?null:r.review()!=null?r.review().rationale():r.reason();
        // 任务过期即失去回写权，即使接管器还未更新 owner_key 也不能发布迟到判分。
        return db.update("""
            UPDATE aqp_execution_attempt SET stage='SCORED',scored=?,problem=?,reason=LEFT(?,500),judge_tokens=?
            WHERE owner_key=? AND finished_at IS NULL AND stage<>'SCORED' AND deadline>NOW(3)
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
            FROM aqp_execution_attempt WHERE owner_key=? AND stage='SCORED' FOR UPDATE
            """,w.owner());
        if(rows.isEmpty())return Optional.empty();
        var row=rows.getFirst();
        var r=PlanCodec.decode(row.get("scored").toString(),TrialResult.class);
        long elapsed=((Number)row.get("elapsed")).longValue();
        boolean initial="RUN".equals(w.kind());
        if(initial){
            if(!executions.finish(w.task().id(),r,elapsed))throw conflict("试次状态已更新，请核对占用记录");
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
