package com.ai.aqp.repository;

import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.CaseItem;
import com.ai.aqp.dto.CaseSpec;
import com.ai.aqp.dto.Workflow.Ref;
import com.ai.aqp.dto.Workflow.Standard;
import com.ai.aqp.exception.EvaluationException;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 审核结果按不可变修订存储，旧修订仍可在历史报告和固定集合中核对。 */
@Repository
@RequiredArgsConstructor
public class StandardRepository {
    private final JdbcTemplate db;

    /** 列出全部修订及审核信息，尚无审核记录的修订按草稿展示。 */
    public List<Standard> list() {
        return db.query("""
                SELECT r.case_id,r.revision,r.spec,COALESCE(s.state,'DRAFT') state,
                       s.basis,s.actor,s.opinion
                FROM aqp_case_revision r LEFT JOIN aqp_standard s USING (case_id,revision)
                ORDER BY r.created_at DESC,r.revision DESC,r.case_id
                """, (r,n) -> new Standard(new CaseItem(UUID.fromString(r.getString(1)), r.getInt(2),
                PlanCodec.decode(r.getString(3),CaseSpec.class)),r.getString(4),r.getString(5),
                r.getString(6),r.getString(7)));
    }

    /** 登记送审人和业务依据，初始状态为待审。 */
    public void submit(Ref ref, String actor, String basis) {
        db.update("""
                INSERT INTO aqp_standard(case_id,revision,author,basis,state,actor)
                VALUES(?,?,?,?,'PENDING',?)
                """, ref.caseId().toString(),ref.revision(),actor,basis,actor);
    }

    /** 同时校验原状态与作者身份，拒绝过期审批和自审。 */
    public void decide(Ref ref, String actor, String expected, String state, String remark) {
        int n = db.update("""
                UPDATE aqp_standard SET state=?,opinion=?,actor=?
                WHERE case_id=? AND revision=? AND state=? AND author<>?
                """,state,remark,actor,ref.caseId().toString(),ref.revision(),expected,actor);
        if (n != 1) throw EvaluationException.conflict("审核状态已变化或存在自审，请刷新后核对");
    }

    /** 逐次追加审核意见，保留每一次状态变化。 */
    public void log(Ref ref, String actor, String state, String remark) {
        db.update("INSERT INTO aqp_decision(case_id,revision,state,actor,remark) VALUES(?,?,?,?,?)",
                ref.caseId().toString(),ref.revision(),state,actor,remark);
    }

    /** 正式提交时使用共享锁，避免从预检到写入批次之间发生撤销。 */
    public boolean approved(CaseItem item, boolean lock) {
        if (item.caseId() == null) return false;
        return !db.queryForList("""
                SELECT revision FROM aqp_standard
                WHERE case_id=? AND revision=? AND state='APPROVED'
                """ + (lock ? " FOR SHARE" : ""),Integer.class,item.caseId().toString(),item.revision()).isEmpty();
    }

    /** 检查指定修订是否失效，写事务可加共享锁。 */
    public boolean expired(CaseItem item,boolean lock) {
        return db.queryForList("SELECT state FROM aqp_standard WHERE case_id=? AND revision=?"
                +(lock?" FOR SHARE":""), String.class,item.caseId().toString(),item.revision()).contains("EXPIRED");
    }

    /** 从集合版本识别快照类型，未关联版本时按探索处理。 */
    public String kind(UUID snapshotId) {
        if (snapshotId == null) return "EXPLORATION";
        return db.queryForList("""
                SELECT kind FROM aqp_version v JOIN aqp_collection c ON c.id=v.collection_id
                WHERE snapshot_id=?
                """,String.class,snapshotId.toString()).stream().findFirst().orElse("EXPLORATION");
    }

    /** 逐题核验当前修订已获批准，任何一项不符即拒绝整批。 */
    public void check(Collection<CaseItem> items, boolean lock) {
        for (CaseItem i : items) if (!approved(i,lock))
            throw EvaluationException.conflict("存在待审、退回或过期修订，请重新核对金标");
    }
}
