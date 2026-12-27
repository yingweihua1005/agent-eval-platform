package com.ai.aqp.repository;

import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.*;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import lombok.RequiredArgsConstructor;

/** 跨实例共享实验版本、原始样本、裁判结论和转正记录。 */
@Repository
@RequiredArgsConstructor
public class QualityRepository {
    private final JdbcTemplate db;

    /** 读取版本号最大的策略供下一轮交换。 */
    public ReviewPolicy current() {
        return PlanCodec.decode(db.queryForObject("SELECT config FROM aqp_policy ORDER BY version DESC LIMIT 1",
                String.class), ReviewPolicy.class);
    }

    /** 按版本倒序展示最近三十次策略配置。 */
    public List<ReviewPolicy> history() {
        return db.query("SELECT config FROM aqp_policy ORDER BY version DESC LIMIT 30",
                (rs,n) -> PlanCodec.decode(rs.getString(1), ReviewPolicy.class));
    }

    /** 新增版本，借助唯一键拒绝并发覆盖。 */
    public void append(ReviewPolicy policy) {
        db.update("INSERT INTO aqp_policy(version,config) VALUES(?,?)", policy.version(), PlanCodec.encode(policy));
    }

    /** 按轮次去重。反馈补录不重新评分，较早的交换响应不能覆盖后来反馈。 */
    public void ingest(OnlineSample s) {
        db.update("""
                INSERT INTO aqp_sample(turn_id,seq_no,version,arm,retrieved,elapsed,payload,rating,resolved,status)
                VALUES(?,?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE
                rating=IF(seq_no<?,?,rating), resolved=IF(seq_no<?,?,resolved),
                payload=IF(seq_no<?,?,payload), seq_no=GREATEST(seq_no,?)
                """, s.turnId(),s.sequence(),s.version(),s.arm(),s.retrieved(),s.elapsed(),PlanCodec.encode(s),
                s.rating(),s.resolved(),s.sampled() ? "QUEUED" : "METRIC",
                s.sequence(),s.rating(),s.sequence(),s.resolved(),s.sequence(),PlanCodec.encode(s),s.sequence());
    }

    /** 条件更新竞争评分权。超时不自动重复请求付费模型。 */
    public Optional<OnlineSample> claim() {
        db.update("""
                UPDATE aqp_sample SET status='ERROR' WHERE status='RUNNING'
                AND started_at < NOW(3) - INTERVAL 90 SECOND
                """);
        return db.query("SELECT payload FROM aqp_sample WHERE status='QUEUED' ORDER BY created_at LIMIT 1",
                (rs,n) -> PlanCodec.decode(rs.getString(1), OnlineSample.class)).stream().findFirst()
                .filter(s -> db.update("""
                        UPDATE aqp_sample SET status='RUNNING',started_at=NOW(3)
                        WHERE turn_id=? AND status='QUEUED'
                        """, s.turnId()) == 1);
    }

    /** 仅运行中的样本可接收裁判结果，忽略已被回收的迟到响应。 */
    public void finish(String turn, Review review) {
        db.update("UPDATE aqp_sample SET status=?,review=? WHERE turn_id=? AND status='RUNNING'",
                review.verdict(),PlanCodec.encode(review),turn);
    }

    /** 清空错误记录并重新入队，已判分样本不参与。 */
    public boolean retry(String id) {
        return db.update("UPDATE aqp_sample SET status='QUEUED',review=NULL WHERE turn_id=? AND status='ERROR'",id)==1;
    }

    /** 判分与转正各保留自己的状态。 */
    public record Observation(OnlineSample sample, String status, Review review, String runId, String confirmedCause,
                              String verification, String confirmedReason) {}

    /** 排除纯指标曝光，关联每个样本最近一次验证的状态。 */
    public List<Observation> observations(String id) {
        return db.query("""
                SELECT s.payload,s.status,s.review,v.run_id,p.cause,
                       COALESCE(t.result->>'$.verdict',t.status),p.reason FROM aqp_sample s
                LEFT JOIN aqp_promotion p ON p.source_id=s.turn_id
                LEFT JOIN aqp_verification v ON v.id=(
                    SELECT MAX(v2.id) FROM aqp_verification v2 WHERE v2.source_id=p.source_id)
                LEFT JOIN aqp_trial t ON t.run_id=v.run_id AND t.position_no=1
                WHERE s.status<>'METRIC' AND (? IS NULL OR s.turn_id=?)
                ORDER BY s.created_at DESC LIMIT 100
                """, (rs,n) -> new Observation(PlanCodec.decode(rs.getString(1), OnlineSample.class), rs.getString(2),
                rs.getString(3)==null ? null : PlanCodec.decode(rs.getString(3), Review.class),
                rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7)),id,id);
    }

    /** 只统计发生过检索的轮次，未反馈用户不混入解决率或满意度分母。 */
    public List<Map<String,Object>> metrics(long version) {
        return db.queryForList("""
                SELECT arm, COUNT(*) exposures, ROUND(AVG(elapsed)) ms, COUNT(rating) ratings,
                ROUND(AVG(rating),2) csat, ROUND(AVG(rating<=2)*100,1) bad,
                ROUND(AVG(resolved)*100,1) solved, SUM(status IN ('PASS','FAIL','WARN')) judged,
                ROUND(AVG(IF(status IN ('PASS','FAIL','WARN'),status='PASS',NULL))*100,1) passRate
                FROM aqp_sample WHERE version=? AND retrieved=1 GROUP BY arm ORDER BY arm
                """,version);
    }

    /** 连接异常来源、金标题、验证批次与原始回答。 */
    public record Link(String sourceId,String origin,String cause,String reason,String caseId,String runId,
                       String originalAnswer) {}

    /** 按来源或批次追溯原答，按来源查询时定位首次验证。 */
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

    /** 同时建立来源到金标的关系和首次验证记录。 */
    public void promote(Link link,String questionKey) {
        db.update("""
                INSERT INTO aqp_promotion(source_id,origin,cause,reason,question_key,case_id,run_id)
                VALUES(?,?,?,?,?,?,?)
                """,link.sourceId(),link.origin(),link.cause(),link.reason(),questionKey,link.caseId(),link.runId());
        db.update("INSERT INTO aqp_verification(source_id,run_id) VALUES(?,?)",link.sourceId(),link.runId());
    }

    /** 父子输入已由 RunPlanner 逐题核实。仅从转正产生的单题批次继承关联。 */
    public void inheritVerification(String parent, String child) {
        db.query("SELECT source_id FROM aqp_verification WHERE run_id=?", (rs,n)->rs.getString(1),parent)
                .stream().findFirst().ifPresent(source ->
                    db.update("INSERT INTO aqp_verification(source_id,run_id) VALUES(?,?)",source,child));
    }
}
