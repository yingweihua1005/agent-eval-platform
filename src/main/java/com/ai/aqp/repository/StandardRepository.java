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

/**
 * 记录用例送审和审批历史，为发布及执行提供修订有效性检查。
 *
 * <p>审核结果按不可变修订存储，旧修订仍可在历史报告和固定集合中核对。</p>
 */
@Repository
@RequiredArgsConstructor
public class StandardRepository {
    private final JdbcTemplate db;

    /**
     * 按创建时间倒序列出所有用例修订，尚未送审的修订显示为 DRAFT。
     *
     * @return 全部用例修订及审核状态
     */
    public List<Standard> list() {
        return db.query("""
                SELECT r.case_id,r.revision,r.spec,CASE WHEN r.disabled THEN 'DISABLED'
                    WHEN CAST(NULLIF(r.spec->>'$.profile.expiresAt','null') AS UNSIGNED)<=UNIX_TIMESTAMP(NOW(3))*1000 THEN 'EXPIRED'
                    ELSE COALESCE(s.state,'DRAFT') END state,
                       s.basis,s.actor,s.opinion
                FROM aqp_case_revision r LEFT JOIN aqp_standard s USING (case_id,revision)
                ORDER BY r.created_at DESC,r.revision DESC,r.case_id
                """, (r,n) -> new Standard(new CaseItem(UUID.fromString(r.getString(1)), r.getInt(2),
                PlanCodec.decode(r.getString(3),CaseSpec.class)),r.getString(4),r.getString(5),
                r.getString(6),r.getString(7)));
    }

    /**
     * 创建用例送审记录。
     *
     * @param ref 用例编号与修订号
     * @param actor 执行操作的认证账号
     * @param basis 用例送审的业务依据
     */
    public void submit(Ref ref, String actor, String basis) {
        db.update("""
                INSERT INTO aqp_standard(case_id,revision,author,basis,state,actor)
                VALUES(?,?,?,?,'PENDING',?)
                """, ref.caseId().toString(),ref.revision(),actor,basis,actor);
    }

    /**
     * 校验原状态后更新审核决定。
     *
     * <p>同时校验原状态与作者身份，拒绝过期审批和自审。</p>
     *
     * @param ref 用例编号与修订号
     * @param actor 执行操作的认证账号
     * @param expected 操作前预期的审核状态
     * @param state 要写入的审核状态
     * @param remark 本次审核意见
     * @throws com.ai.aqp.exception.EvaluationException 修订状态已改变或审核人与编辑人为同一账号时
     */
    public void decide(Ref ref, String actor, String expected, String state, String remark) {
        int n = db.update("""
                UPDATE aqp_standard SET state=?,opinion=?,actor=?
                WHERE case_id=? AND revision=? AND state=? AND author<>?
                    AND NOT EXISTS (SELECT 1 FROM aqp_case_revision r WHERE r.case_id=aqp_standard.case_id
                        AND r.revision=aqp_standard.revision AND r.created_by=?)
                """,state,remark,actor,ref.caseId().toString(),ref.revision(),expected,actor,actor);
        if (n != 1) throw EvaluationException.conflict("审核状态已变化或存在自审，请刷新后核对");
    }

    /**
     * 追加审核操作和意见。
     *
     * <p>逐次追加审核意见，保留每一次状态变化。</p>
     *
     * @param ref 用例编号与修订号
     * @param actor 执行操作的认证账号
     * @param state 要写入的审核状态
     * @param remark 本次审核意见
     */
    public void log(Ref ref, String actor, String state, String remark) {
        db.update("INSERT INTO aqp_decision(case_id,revision,state,actor,remark) VALUES(?,?,?,?,?)",
                ref.caseId().toString(),ref.revision(),state,actor,remark);
    }

    /**
     * 按题号和修订号检查是否获批。正式提交时可加共享锁，将本次检查到事务结束之间的审批状态固定下来。
     *
     * @param item 评测用例及其修订信息
     * @param lock 是否锁定读取的记录
     * @return 指定修订是否已通过审核
     */
    public boolean approved(CaseItem item, boolean lock) {
        if (item.caseId() == null || expired(item,lock)) return false;
        return !db.queryForList("""
                SELECT revision FROM aqp_standard
                WHERE case_id=? AND revision=? AND state='APPROVED'
                """ + (lock ? " FOR SHARE" : ""),Integer.class,item.caseId().toString(),item.revision()).isEmpty();
    }

    /**
     * 判断指定修订是否已失效。
     *
     * <p>检查指定修订是否失效，写事务可加共享锁。</p>
     *
     * @param item 评测用例及其修订信息
     * @param lock 是否锁定读取的记录
     * @return 指定修订是否已失效
     */
    public boolean expired(CaseItem item,boolean lock) {
        return db.queryForList("""
                SELECT r.disabled OR COALESCE(s.state='EXPIRED',FALSE)
                    OR COALESCE(CAST(NULLIF(r.spec->>'$.profile.expiresAt','null') AS UNSIGNED)<=UNIX_TIMESTAMP(NOW(3))*1000,FALSE)
                FROM aqp_case_revision r LEFT JOIN aqp_standard s USING(case_id,revision)
                WHERE r.case_id=? AND r.revision=?
                """+(lock?" FOR SHARE":""), Boolean.class,item.caseId().toString(),item.revision()).stream().findFirst().orElse(true);

    }

    /**
     * 查询快照关联的题集类型。
     *
     * <p>从集合版本识别快照类型，未关联版本时按探索处理。</p>
     *
     * @param snapshotId 已发布的题集快照编号
     * @return 快照关联的题集类型
     */
    public String kind(UUID snapshotId) {
        if (snapshotId == null) return "EXPLORATION";
        return db.queryForList("""
                SELECT kind FROM aqp_version v JOIN aqp_collection c ON c.collection_id=v.collection_id
                WHERE snapshot_id=?
                """,String.class,snapshotId.toString()).stream().findFirst().orElse("EXPLORATION");
    }

    /**
     * 核验所有指定用例的审批有效性。
     *
     * <p>逐题核验当前修订已获批准，任何一项不符即拒绝整批。</p>
     *
     * @param items 按提交顺序排列的用例
     * @param lock 是否锁定读取的记录
     * @throws com.ai.aqp.exception.EvaluationException 题目修订未获批准、被退回或已经失效时
     */
    public void check(Collection<CaseItem> items, boolean lock) {
        for (CaseItem i : items) if (!approved(i,lock))
            throw EvaluationException.conflict("存在待审、退回或过期修订，请重新核对金标");
    }
}
