package com.ai.aqp.repository;

import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.*;
import com.ai.aqp.dto.Workflow.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import static com.ai.aqp.exception.EvaluationException.*;

/** 单项目一致性边界。冻结、全量派发、复核和复发均先取同一项目行锁，不跨模型调用持锁。 */
@Repository
@RequiredArgsConstructor
public class ProjectRepository {
    private final JdbcTemplate db;

    /** 锁住唯一的项目控制行，让保护范围和候选批次在事务内保持一致。 */
    public void lock() {
        db.queryForObject("SELECT id FROM aqp_gate WHERE id=1 FOR UPDATE",Integer.class);
    }

    /** 按题号读取项目当前所有受保护的固定修订。 */
    public List<CaseItem> protectedItems() {
        return db.query("""
                SELECT p.case_id,p.revision,c.spec FROM aqp_protected p
                JOIN aqp_case_revision c USING(case_id,revision) ORDER BY p.case_id
                """,(r,n)->new CaseItem(UUID.fromString(r.getString(1)),r.getInt(2),
                        PlanCodec.decode(r.getString(3),CaseSpec.class)));
    }

    /** 要求保护集合非空且全部命中同一修订，空集合不能自动满足全量要求。 */
    public boolean covers(List<CaseItem> items) {
        var required=protectedItems();
        return !required.isEmpty() && new HashSet<>(items).containsAll(required);
    }

    /** 新版可以增加保护，不能以局部版本替代既有保护。变更修订必须独立批准。 */
    public void extend(List<CaseItem> items) {
        lock();
        var old=new HashMap<UUID,CaseItem>();
        protectedItems().forEach(x->old.put(x.caseId(),x));
        boolean changed=false;
        for (var i:items) {
            var prior=old.putIfAbsent(i.caseId(),i);
            if (prior==null) {
                db.update("INSERT INTO aqp_protected(case_id,revision) VALUES(?,?)",i.caseId().toString(),i.revision());
                changed=true;
            } else if (!prior.equals(i)) throw conflict("回归保护修订不同，请先由审核人批准替代");
        }
        if (old.size()>500) throw conflict("项目保护超过 500 题，拒绝生成不完整基线");
        if (changed) invalidate();
    }

    /** 清空已不满足保护条件的候选，等待新的全量回归。 */
    public void invalidate() { db.update("UPDATE aqp_gate SET candidate=NULL WHERE id=1"); }

    /** 只有覆盖当前保护范围的批次才可成为候选。 */
    public void nominate(String runId,List<CaseItem> items) {
        if (covers(items)) db.update("UPDATE aqp_gate SET candidate=? WHERE id=1",runId);
    }

    /** 工作台可从旧问题直接定位到当前候选批次。空值表示变更后仍待重跑。 */
    public String candidate() {
        return db.queryForObject("SELECT COALESCE(candidate,'') FROM aqp_gate WHERE id=1",String.class);
    }

    /** 按时间顺序列出已批准的修订替代关系。 */
    public List<Replacement> changes() {
        return db.query("SELECT case_id,old_rev,new_rev,reason FROM aqp_replacement ORDER BY created_at",
                (r,n)->new Replacement(new Ref(UUID.fromString(r.getString(1)),r.getInt(2)),
                        new Ref(UUID.fromString(r.getString(1)),r.getInt(3)),r.getString(4)));
    }

    /** 核对报告对应的批次是否仍是项目候选。 */
    public boolean current(String runId) {
        return Boolean.TRUE.equals(db.queryForObject(
                "SELECT COUNT(*)>0 FROM aqp_gate WHERE candidate=?",Boolean.class,runId));
    }

    /** 按时间倒序追溯某个问题关联的失败试次。 */
    public List<Incident> events(String issue) {
        return db.query("""
                SELECT t.trial_id,t.run_id,UNIX_TIMESTAMP(t.completed_at)*1000
                FROM aqp_incident i JOIN aqp_trial t USING(trial_id)
                WHERE i.issue_id=? ORDER BY t.completed_at DESC,t.position_no
                """,(r,n)->new Incident(r.getString(1),r.getString(2),
                        java.time.Instant.ofEpochMilli(r.getLong(3)).toString()),issue);
    }

    /** 失败事实与试次完成原子落库。兼顾原单复验、同源失败重跑及跨集合的同一保护项。 */
    public void failure(String trialId) { failure(trialId,true); }

    /** 复现实验只为已经有关联的问题补充原始证据，不能自行撤销上次正式复验或发布候选。 */
    public void failure(String trialId,boolean formal) {
        var ids=db.queryForList("""
                SELECT DISTINCT i.id FROM aqp_trial t JOIN aqp_lineage l USING(trial_id)
                JOIN aqp_trial root ON root.trial_id=l.root_id
                JOIN aqp_issue i ON i.root_id=l.root_id OR EXISTS (
                    SELECT 1 FROM aqp_issue_run x WHERE x.issue_id=i.id AND x.phase='VERIFY'
                    AND x.run_id IN(t.run_id,root.run_id))
                    OR JSON_CONTAINS(i.required_items,JSON_OBJECT('caseId',t.spec->>'$.caseId',
                        'revision',CAST(t.spec->>'$.revision' AS UNSIGNED)))
                WHERE t.trial_id=?
                """,String.class,trialId);
        for (String issue:ids) {
            db.update("INSERT INTO aqp_incident(issue_id,trial_id) VALUES(?,?) ON DUPLICATE KEY UPDATE trial_id=trial_id",issue,trialId);
            if(!formal)continue;
            db.update("UPDATE aqp_issue SET pending='RELAPSE' WHERE id=?",issue);
        }
        if (formal && Boolean.TRUE.equals(db.queryForObject("""
                SELECT COUNT(*)>0 FROM aqp_trial t JOIN aqp_protected p
                ON p.case_id=t.spec->>'$.caseId' AND p.revision=t.spec->>'$.revision'
                WHERE t.trial_id=?
                """,Boolean.class,trialId))) invalidate();
    }

    /** 只允许同一题向前升级。保留原始试次和原报告，用变更流水解释现在的义务来源。 */
    public void replace(Replacement change,CaseItem replacement,String actor) {
        var old=change.oldRef();
        String id=old.caseId().toString();
        if (!actor.equals("reviewer") || !old.caseId().equals(replacement.caseId())
                || replacement.revision()<=old.revision()) throw invalid("仅审核人能批准同一题的后续修订");
        if (db.queryForList("""
                SELECT state FROM aqp_standard WHERE case_id=? AND revision=?
                AND state IN ('REJECTED','EXPIRED','APPROVED') FOR UPDATE
                """,String.class,id,old.revision()).isEmpty()) throw conflict("旧版尚未完成审核");
        if (db.queryForObject("SELECT COUNT(*) FROM aqp_replacement WHERE case_id=? AND old_rev=?",
                Integer.class,id,old.revision())>0) throw conflict("旧修订已被替代");
        db.update("INSERT INTO aqp_replacement(case_id,old_rev,new_rev,actor,reason) VALUES(?,?,?,?,?)",
                id,old.revision(),replacement.revision(),actor,change.reason());
        int changed=db.update("UPDATE aqp_protected SET revision=? WHERE case_id=? AND revision=?",
                replacement.revision(),id,old.revision());
        var affected=db.queryForList("""
                SELECT id FROM aqp_issue WHERE JSON_CONTAINS(required_items,
                JSON_OBJECT('caseId',?,'revision',CAST(? AS UNSIGNED))) FOR UPDATE
                """,String.class,id,old.revision());
        for (String issue:affected) {
            var prior=PlanCodec.decode(db.queryForObject("SELECT required_items FROM aqp_issue WHERE id=?",
                    String.class,issue),CaseItem[].class);
            var next=Arrays.stream(prior).map(i->Ref.of(i).equals(old)?replacement:i).toList();
            db.update("UPDATE aqp_issue SET required_items=?,pending='RECHECK' WHERE id=?",PlanCodec.encode(next),issue);
        }
        // 非保护题的修订不应撤销无关候选。
        if (changed>0) invalidate();
    }

    /** 历史报告可在换版之后首次归因，按审核链恢复当前必测版本，不回写旧答案。 */
    public Ref effective(Ref ref) {
        Map<Ref,Ref> next=new HashMap<>();
        for (var r:changes()) next.put(r.oldRef(),r.newRef());
        while (next.containsKey(ref)) {
            var target=next.get(ref);
            if (target.revision()<=ref.revision()) throw conflict("替代关系异常");
            ref=target;
        }
        return ref;
    }

    /** 检查同一题的两个修订能否通过已批准的替代链衔接，原修订自身也匹配。 */
    public boolean successor(CaseItem old,CaseItem now) {
        if (now==null || !old.caseId().equals(now.caseId())) return false;
        int revision=old.revision();
        while(revision<now.revision()) {
            var next=db.queryForList("SELECT new_rev FROM aqp_replacement WHERE case_id=? AND old_rev=?",
                    Integer.class,old.caseId().toString(),revision);
            if (next.isEmpty() || next.getFirst()<=revision) return false;
            revision=next.getFirst();
        }
        return revision==now.revision();
    }
}
