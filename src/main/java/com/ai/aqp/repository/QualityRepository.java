package com.ai.aqp.repository;

import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.*;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import lombok.RequiredArgsConstructor;

/**
 * 保存抽样策略、在线样本及评分，追踪问题转正后的验证记录。
 *
 * <p>跨实例共享实验版本、原始样本、裁判结论和转正记录。</p>
 */
@Repository
@RequiredArgsConstructor
public class QualityRepository {
    private final JdbcTemplate db;

    /**
     * 读取最新质检策略。
     *
     * @return 最新质检策略
     */
    public ReviewPolicy current() {
        return PlanCodec.decode(db.queryForObject("SELECT config FROM aqp_policy ORDER BY version DESC LIMIT 1",
                String.class), ReviewPolicy.class);
    }

    /**
     * 列出最近的策略版本。
     *
     * @return 最近的策略版本
     */
    public List<ReviewPolicy> history() {
        return db.query("SELECT config FROM aqp_policy ORDER BY version DESC LIMIT 30",
                (rs,n) -> PlanCodec.decode(rs.getString(1), ReviewPolicy.class));
    }

    /**
     * 追加质检策略版本。
     *
     * <p>新增版本，借助唯一键拒绝并发覆盖。</p>
     *
     * @param policy 待保存的在线质检策略
     */
    public void append(ReviewPolicy policy) {
        db.update("INSERT INTO aqp_policy(version,config) VALUES(?,?)", policy.version(), PlanCodec.encode(policy));
    }

    /** 读取指定 Agent 最新发布版本，未配置时默认禁止采集。
     * @param port 主目标端口
     * @return 当前授权范围与抽检规则
     */
    public SamplingPlan sampling(int port){
        return db.query("SELECT config FROM aqp_sampling WHERE agent_port=? ORDER BY version DESC LIMIT 1",
            (rs,n)->PlanCodec.decode(rs.getString(1),SamplingPlan.class),port).stream().findFirst()
            .orElse(new SamplingPlan(0,List.of(),List.of()));
    }

    /** 仅返回已提交但未收到回执的事件，重启后继续确认。
     * @param port 实际接入端口
     * @return 最早一批编号
     */
    public List<String> pending(int port){
        return db.query("SELECT event_key FROM aqp_quality_event WHERE agent_port=? AND confirmed_at IS NULL ORDER BY id LIMIT 50",
            (rs,n)->rs.getString(1),port);
    }

    /** 仅在 Agent 成功处理整批确认后调用，响应丢失则允许下次重发。
     * @param keys 本次实际发送的编号
     */
    public void confirmed(List<String> keys){
        for(String key:keys) db.update("UPDATE aqp_quality_event SET confirmed_at=NOW(3) WHERE event_key=? AND confirmed_at IS NULL",key);
    }

    /** 收件与样本状态同事务。反馈只可能把未采入的指标提升一次，迟到事件不覆盖新状态。
     * @param port 原始服务端口
     * @param event Agent 投递的事件
     */
    @org.springframework.transaction.annotation.Transactional
    public void ingest(int port,QualityEvent event){
        var s=event.sample();
        boolean failed=event.type().equals("FAILURE");
        String payload=PlanCodec.encode(s);
        try {
            db.update("""
                INSERT INTO aqp_quality_event(event_key,agent_port,turn_id,attempt_no,event_type,seq_no,rating,resolved,occurred_ms,incident,sampling_version)
                VALUES(?,?,?,?,?,?,?,?,?,?,?)
                """,event.key(),port,s.turnId(),s.attempt(),event.type(),s.sequence(),s.rating(),s.resolved(),event.occurredMs(),
                failed?payload:null,s.samplingVersion());
        } catch(org.springframework.dao.DuplicateKeyException duplicate){
            // 已经确认过的事件也可以再次投递，例如对端从备份恢复。重新安排确认，不发起评分。
            db.update("UPDATE aqp_quality_event SET confirmed_at=NULL WHERE event_key=?",event.key());
            return;
        }
        String status=!s.sampled()?"METRIC":failed?"INCIDENT":"QUEUED";
        db.update("""
            INSERT INTO aqp_sample(turn_id,seq_no,version,arm,retrieved,elapsed,payload,rating,resolved,status,occurred_ms,owner_tag)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?) AS fresh ON DUPLICATE KEY UPDATE
                status=IF(fresh.seq_no>aqp_sample.seq_no AND aqp_sample.status IN ('METRIC','INCIDENT'),fresh.status,aqp_sample.status),
                version=IF(fresh.seq_no>aqp_sample.seq_no,fresh.version,aqp_sample.version),
                arm=IF(fresh.seq_no>aqp_sample.seq_no,fresh.arm,aqp_sample.arm),
                elapsed=IF(fresh.seq_no>aqp_sample.seq_no,fresh.elapsed,aqp_sample.elapsed),
                retrieved=IF(fresh.seq_no>aqp_sample.seq_no,fresh.retrieved,aqp_sample.retrieved),
                occurred_ms=IF(fresh.seq_no>aqp_sample.seq_no,fresh.occurred_ms,aqp_sample.occurred_ms),
                rating=IF(fresh.seq_no>aqp_sample.seq_no,fresh.rating,aqp_sample.rating),
                resolved=IF(fresh.seq_no>aqp_sample.seq_no,fresh.resolved,aqp_sample.resolved),
                payload=IF(fresh.seq_no>aqp_sample.seq_no,fresh.payload,aqp_sample.payload),
                seq_no=GREATEST(aqp_sample.seq_no,fresh.seq_no)
            """,s.turnId(),s.sequence(),s.version(),s.arm(),s.retrieved(),s.elapsed(),payload,s.rating(),s.resolved(),status,
            s.occurredMs(),event.ownerTag());
    }

    /**
     * 领取待评分的在线样本，无可领取项时为空。
     *
     * <p>条件更新竞争评分权。超时不自动重复请求付费模型。</p>
     *
     * @return 待评分的在线样本，无可领取项时为空
     */
    public Optional<OnlineSample> claim() {
        // 执行日志已将超时调用转为待核实。这里仅抢占未派发的样本。
        return db.query("SELECT payload FROM aqp_sample WHERE status='QUEUED' ORDER BY created_at LIMIT 1",
                (rs,n) -> PlanCodec.decode(rs.getString(1), OnlineSample.class)).stream().findFirst()
                .filter(s -> db.update("""
                        UPDATE aqp_sample SET status='RUNNING',started_at=NOW(3)
                        WHERE turn_id=? AND status='QUEUED'
                        """, s.turnId()) == 1);
    }

    /**
     * 按轮次号写回当前处于 RUNNING 的样本。更新条件只核对状态和轮次号，无法区分同一轮重试前后的响应。
     *
     * @param turn 在线样本所属的轮次编号
     * @param review 在线样本的模型评分
     */
    public void finish(String turn, Review review) {
        db.update("UPDATE aqp_sample SET status=?,review=? WHERE turn_id=? AND status='RUNNING'",
                review.verdict(),PlanCodec.encode(review),turn);
    }

    /**
     * 将裁判错误的样本重新入队。
     *
     * <p>清空错误记录并重新入队，已判分样本不参与。</p>
     *
     * @param id 待重试样本的轮次编号
     * @return 是否成功重新排队
     */
    public boolean retry(String id) {
        return db.update("""
                UPDATE aqp_sample SET status='QUEUED',review=NULL WHERE turn_id=? AND status='ERROR'
                AND NOT EXISTS (SELECT 1 FROM aqp_execution_attempt a WHERE a.turn_id=aqp_sample.turn_id
                    AND a.kind='ONLINE' AND (a.finished_at IS NULL OR (a.stage='VERIFY' AND a.checked_by IS NULL)))
                """,id)==1;
    }

    /**
     * 在线样本的质检处理进度。
     *
     * <p>判分与转正各保留自己的状态。</p>
     *
     * @param sample 问答样本
     * @param status 质检状态
     * @param review 裁判记录
     * @param runId 关联批次编号
     * @param confirmedCause 人工确认的根因
     * @param verification 验证情况
     * @param humanFailed 最新人工结论是否不通过
     * @param confirmedReason 人工确认依据
     */
    public record Observation(OnlineSample sample, String status, Review review, String runId, String confirmedCause,
                              String verification, String confirmedReason,boolean humanFailed) {}

    /**
     * 排除只采集指标的轮次，按轮次定位样本，并关联最近一次验证批次首个试次的结论或状态。
     *
     * @param id 指定的样本轮次编号，传 null 时查询首页并附加下一页标记行
     * @return 带质检及验证进展的样本
     */
    public List<Observation> observations(String id) {
        return observations(id,0,"",0,Long.MAX_VALUE);
    }

    /** 按源端发生时间和状态查询，额外取一行用于判断还有没有下一页。
     * @param id 精确轮次，空值查询列表
     * @param page 从零开始的页码
     * @param status 状态或 BAD 差评，空值不过滤
     * @param from 起始毫秒
     * @param until 截止毫秒，不包含
     * @return 至多二十六行
     */
    public List<Observation> observations(String id,int page,String status,long from,long until){
        return db.query("""
                SELECT s.payload,s.status,s.review,v.run_id,p.cause,
                       COALESCE(t.result->>'$.verdict',t.status),p.reason,
                       COALESCE((SELECT decision FROM aqp_inspection_action WHERE kind='ONLINE' AND source_id=s.turn_id
                           AND action='REVIEW' ORDER BY id DESC LIMIT 1),
                           (SELECT decision FROM aqp_inspection WHERE kind='ONLINE' AND source_id=s.turn_id))='FAIL'
                       FROM aqp_sample s
                LEFT JOIN aqp_promotion p ON p.source_id=s.turn_id
                LEFT JOIN aqp_verification v ON v.id=(
                    SELECT MAX(v2.id) FROM aqp_verification v2 WHERE v2.source_id=p.source_id)
                LEFT JOIN aqp_trial t ON t.run_id=v.run_id AND t.position_no=1
                WHERE s.status<>'METRIC' AND (? IS NULL OR s.turn_id=?)
                AND (?='' OR s.status=? OR (?='BAD' AND (s.rating<=2 OR s.resolved=0)))
                AND COALESCE(s.occurred_ms,UNIX_TIMESTAMP(s.created_at)*1000)>=?
                AND COALESCE(s.occurred_ms,UNIX_TIMESTAMP(s.created_at)*1000)<?
                ORDER BY COALESCE(s.occurred_ms,UNIX_TIMESTAMP(s.created_at)*1000) DESC,s.id DESC LIMIT 26 OFFSET ?
                """, (rs,n) -> new Observation(PlanCodec.decode(rs.getString(1), OnlineSample.class), rs.getString(2),
                rs.getString(3)==null ? null : PlanCodec.decode(rs.getString(3), Review.class),
                rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7),rs.getBoolean(8)),id,id,status,status,status,from,until,page*25);
    }

    /**
     * 按实验分组汇总检索轮次的用户反馈指标。
     *
     * <p>只统计发生过检索的轮次，未反馈用户不混入解决率或满意度分母。</p>
     *
     * @param version 质检策略版本号
     * @return 检索轮次的用户反馈指标
     */
    public List<Map<String,Object>> metrics(long version) {
        // 曝光包含只计指标的检索轮次。用户评分和解决反馈分别排除各自空值，裁判通过率只以 PASS、FAIL、WARN 为分母。
        return db.queryForList("""
                SELECT arm,COUNT(DISTINCT owner_tag) users, COUNT(*) exposures, ROUND(AVG(elapsed)) ms, COUNT(rating) ratings,
                ROUND(AVG(rating),2) csat, ROUND(AVG(rating<=2)*100,1) bad,
                ROUND(AVG(resolved)*100,1) solved, SUM(status IN ('PASS','FAIL','WARN')) judged,
                ROUND(AVG(IF(status IN ('PASS','FAIL','WARN'),status='PASS',NULL))*100,1) passRate
                FROM aqp_sample WHERE version=? AND retrieved=1 GROUP BY arm ORDER BY arm
                """,version);
    }

    /**
     * 转正用例与原问题的关联。
     *
     * <p>连接异常来源、金标题、验证批次与原始回答。</p>
     *
     * @param sourceId 来源编号
     * @param origin 来源类型
     * @param cause 确认根因
     * @param reason 确认理由
     * @param caseId 用例编号
     * @param runId 复测批次编号
     * @param originalAnswer 原始回答
     */
    public record Link(String sourceId,String origin,String cause,String reason,String caseId,String runId,
                       String originalAnswer) {}

    /**
     * 追溯样本转正和验证关系，无关联时为空。
     *
     * <p>按来源或批次追溯原答，按来源查询时定位首次验证。</p>
     *
     * @param id 样本来源或验证批次编号
     * @return 样本转正和验证关系，无关联时为空
     */
    public Optional<Link> link(String id) {
        return db.query("""
                SELECT p.source_id,p.origin,p.cause,p.reason,p.case_id,v.run_id,COALESCE(s.payload->>'$.answer',t.result->>'$.answer') AS original_answer
                FROM aqp_promotion p JOIN aqp_verification v ON v.source_id=p.source_id
                LEFT JOIN aqp_sample s ON s.turn_id=p.source_id AND p.origin='online'
                LEFT JOIN aqp_trial t ON t.trial_id=p.source_id AND p.origin='trial'
                WHERE v.run_id=? OR p.source_id=? ORDER BY v.id LIMIT 1
                """,(rs,n)->new Link(rs.getString("source_id"),rs.getString("origin"),rs.getString("cause"),
                rs.getString("reason"),rs.getString("case_id"),rs.getString("run_id"),rs.getString("original_answer")),
                id,id).stream().findFirst();
    }

    /**
     * 登记来源、金标和首次复测之间的关系。
     *
     * <p>同时建立来源到金标的关系和首次验证记录。</p>
     *
     * @param link 原始样本与新用例及复测的关联
     * @param questionKey 规范化后的问题去重键
     * @param input 补充的背景、前提和判据
     */
    public void promote(Link link,String questionKey,Promotion input) {
        db.update("""
                INSERT INTO aqp_promotion(source_id,origin,cause,reason,question_key,case_id,run_id)
                VALUES(?,?,?,?,?,?,?)
                """,link.sourceId(),link.origin(),link.cause(),link.reason(),questionKey,link.caseId(),link.runId());
        db.update("""
            UPDATE aqp_promotion SET context_json=JSON_OBJECT('context',?,'precondition',?,'basis',?,'answer',
                (SELECT payload->>'$.answer' FROM aqp_sample WHERE turn_id=?),'gold',CAST(? AS JSON)) WHERE source_id=?
            """,input.context(),input.precondition(),input.basis(),link.sourceId(),PlanCodec.encode(input.gold()),link.sourceId());
        db.update("INSERT INTO aqp_verification(source_id,run_id) VALUES(?,?)",link.sourceId(),link.runId());
    }

    /**
     * 父批次已有转正验证记录时，复制其来源编号到子批次。父子题目的一致性由调用方校验。
     *
     * @param parent 父批次编号
     * @param child 子批次编号
     */
    public void inheritVerification(String parent, String child) {
        db.query("SELECT source_id FROM aqp_verification WHERE run_id=?", (rs,n)->rs.getString(1),parent)
                .stream().findFirst().ifPresent(source ->
                    db.update("INSERT INTO aqp_verification(source_id,run_id) VALUES(?,?)",source,child));
    }
    /** 防止同一来源的修改请求误用已转正的旧结果。
     * @param input 转正请求
     * @return 业务背景及依据是否相同
     */
    public boolean sameContext(Promotion input){
        return db.queryForObject("""
            SELECT COALESCE(NULLIF(context_json->>'$.context','null'),'')=COALESCE(?,'')
              AND COALESCE(NULLIF(context_json->>'$.precondition','null'),'')=COALESCE(?,'')
              AND COALESCE(NULLIF(context_json->>'$.basis','null'),'')=COALESCE(?,'')
            FROM aqp_promotion WHERE source_id=?
            """,Boolean.class,input.context(),input.precondition(),input.basis(),input.sourceId().toString());
    }

}
