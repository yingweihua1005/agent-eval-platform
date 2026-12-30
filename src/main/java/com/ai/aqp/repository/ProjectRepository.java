package com.ai.aqp.repository;

import com.ai.aqp.security.Member;
import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.*;
import com.ai.aqp.dto.Workflow.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import static com.ai.aqp.exception.EvaluationException.*;

/**
 * 维护项目必测用例、候选批次和复发事件，并协调项目级并发更新。
 *
 * <p>单项目一致性边界。冻结、全量派发、复核和复发均先取同一项目行锁，不跨模型调用持锁。</p>
 */
@Repository
@RequiredArgsConstructor
public class ProjectRepository {
    private final JdbcTemplate db;

    /** 锁定项目控制行以串行处理项目级变更。 */
    public void lock() {
        db.queryForObject("SELECT id FROM aqp_gate WHERE id=1 FOR UPDATE",Integer.class);
    }

    /**
     * 查询当前要求回归验证的用例修订。
     *
     * <p>按题号读取项目当前所有受保护的固定修订。</p>
     *
     * @return 当前要求回归验证的用例修订
     */
    public List<CaseItem> protectedItems() {
        return db.query("""
                SELECT p.case_id,p.revision,c.spec FROM aqp_protected p
                JOIN aqp_case_revision c USING(case_id,revision) ORDER BY p.case_id
                """,(r,n)->new CaseItem(UUID.fromString(r.getString(1)),r.getInt(2),
                        PlanCodec.decode(r.getString(3),CaseSpec.class)));
    }

    /**
     * 按问题单的必测修订拆分项目保护清单，供运行预检和提交时复核。
     *
     * @param selection BASE_CASE 取未关联问题的保护项，BAD_CASE 取关联项，FULL_REGRESSION 取全部
     * @return 当前范围要求的完整用例，同一修订被多张问题单引用时只返回一次
     */
    public List<CaseItem> regressionItems(String selection) {
        var protectedCases=protectedItems();
        if ("FULL_REGRESSION".equals(selection)) return protectedCases;
        // 已关闭的问题仍要防止复发。只认现行必测修订，不把同题的旧版或未入集的问题算进来。
        var linked=new HashSet<>(db.query("""
                SELECT DISTINCT x.case_id,x.revision FROM aqp_issue i
                JOIN JSON_TABLE(i.required_items, '$[*]' COLUMNS(
                    case_id VARCHAR(36) PATH '$.caseId', revision INT PATH '$.revision'
                )) x ON TRUE
                """,(r,n)->new Ref(UUID.fromString(r.getString(1)),r.getInt(2))));
        boolean bad="BAD_CASE".equals(selection);
        return protectedCases.stream().filter(i->linked.contains(Ref.of(i))==bad).toList();
    }

    /**
     * 判断输入题目是否覆盖受保护的修订。
     *
     * <p>要求保护集合非空且全部命中同一修订，空集合不能自动满足全量要求。</p>
     *
     * @param items 按提交顺序排列的用例
     * @return 仅当保护范围非空，且所有受保护的用例修订均包含在输入中时返回 true
     */
    public boolean covers(List<CaseItem> items) {
        var required=protectedItems();
        return !required.isEmpty() && new HashSet<>(items).containsAll(required);
    }

    /**
     * 将必测修订加入项目保护范围。
     *
     * <p>新版可以增加保护，不能以局部版本替代既有保护。变更修订必须独立批准。</p>
     *
     * @param items 按提交顺序排列的用例
     * @throws com.ai.aqp.exception.EvaluationException 同一题已保护其他修订，或扩展后保护题数超过 500 时
     */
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
        // 只要新增了必测题，已有候选就需要重新验证。重复加入相同修订不影响候选。
        if (changed) invalidate();
    }

    /**
     * 使现有候选批次失效。
     *
     * <p>清空已不满足保护条件的候选，等待新的全量回归。</p>
     */
    public void invalidate() { db.update("UPDATE aqp_gate SET candidate=NULL WHERE id=1"); }

    /**
     * 将满足条件的批次登记为候选。
     *
     * <p>只有覆盖当前保护范围的批次才可成为候选。</p>
     *
     * @param runId 评测批次编号
     * @param items 按提交顺序排列的用例
     */
    public void nominate(String runId,List<CaseItem> items) {
        if (covers(items)) db.update("UPDATE aqp_gate SET candidate=? WHERE id=1",runId);
    }

    /**
     * 查询当前候选批次编号。
     *
     * <p>空值表示变更后仍待重跑。</p>
     *
     * @return 当前候选批次编号，数据库未指定候选时返回空字符串
     */
    public String candidate() {
        return db.queryForObject("SELECT COALESCE(candidate,'') FROM aqp_gate WHERE id=1",String.class);
    }

    /**
     * 查询已批准的修订替换历史。
     *
     * <p>按时间顺序列出已批准的修订替代关系。</p>
     *
     * @return 已批准的修订替换历史
     */
    public List<Replacement> changes() {
        return db.query("SELECT case_id,old_rev,new_rev,reason FROM aqp_replacement ORDER BY created_at",
                (r,n)->new Replacement(new Ref(UUID.fromString(r.getString(1)),r.getInt(2)),
                        new Ref(UUID.fromString(r.getString(1)),r.getInt(3)),r.getString(4)));
    }

    /**
     * 判断指定批次是否仍为当前候选。
     *
     * @param runId 评测批次编号
     * @return 指定批次是否仍为当前候选
     */
    public boolean current(String runId) {
        return Boolean.TRUE.equals(db.queryForObject(
                "SELECT COUNT(*)>0 FROM aqp_gate WHERE candidate=?",Boolean.class,runId));
    }

    /**
     * 查询问题单关联的复发事件。
     *
     * <p>按时间倒序追溯某个问题关联的失败试次。</p>
     *
     * @param issue 问题单编号
     * @return 问题单关联的复发事件
     */
    public List<Incident> events(String issue) {
        return db.query("""
                SELECT t.trial_id,t.run_id,UNIX_TIMESTAMP(t.completed_at)*1000
                FROM aqp_incident i JOIN aqp_trial t USING(trial_id)
                WHERE i.issue_id=? ORDER BY t.completed_at DESC,t.position_no
                """,(r,n)->new Incident(r.getString(1),r.getString(2),
                        java.time.Instant.ofEpochMilli(r.getLong(3)).toString()),issue);
    }

    /**
     * 按正式验证处理失败试次，记录关联问题的复发事件，并检查是否需要清除项目候选批次。
     *
     * @param trialId 评测试次编号
     */
    public void failure(String trialId) { failure(trialId,true); }

    /**
     * 按验证范围处理失败试次及复发事件。
     *
     * <p>复现实验只为已经有关联的问题补充原始证据，不能自行撤销上次正式复验或发布候选。</p>
     *
     * @param trialId 评测试次编号
     * @param formal 是否按正式验证处理该失败
     */
    public void failure(String trialId,boolean formal) {
        // 通过同根试次、关联的 VERIFY 批次或问题要求的同一题目修订查找受影响的问题，多个条件命中只记录一次。
        var ids=db.queryForList("""
                SELECT DISTINCT i.issue_id FROM aqp_trial t JOIN aqp_lineage l USING(trial_id)
                JOIN aqp_trial root ON root.trial_id=l.root_id
                JOIN aqp_issue i ON i.root_id=l.root_id OR EXISTS (
                    SELECT 1 FROM aqp_issue_run x WHERE x.issue_id=i.issue_id AND x.phase='VERIFY'
                    AND x.run_id IN(t.run_id,root.run_id))
                    OR JSON_CONTAINS(i.required_items,JSON_OBJECT('caseId',t.spec->>'$.caseId',
                        'revision',CAST(t.spec->>'$.revision' AS UNSIGNED)))
                WHERE t.trial_id=?
                """,String.class,trialId);
        for (String issue:ids) {
            db.update("INSERT INTO aqp_incident(issue_id,trial_id) VALUES(?,?) ON DUPLICATE KEY UPDATE trial_id=trial_id",issue,trialId);
            // 复现实验的失败仍留下事件，只有正式失败才改变问题状态并可能撤销当前候选。
            if(!formal)continue;
            // 关联的正式失败自动重新打开原单，不允许旧关闭依据遮蔽复发。
            db.update("""
                INSERT INTO aqp_issue_action(issue_id,action,title,category,severity,owner_name,note,actor)
                SELECT issue_id,'RELAPSE',title,category,severity,owner_name,?,'SYSTEM'
                FROM aqp_issue_action WHERE issue_id=? ORDER BY id DESC LIMIT 1
                ""","正式评测失败 "+trialId,issue);
            db.update("UPDATE aqp_issue SET pending='RELAPSE' WHERE issue_id=?",issue);
        }
        // 撤销候选取决于失败的题目修订是否受保护，即使尚未建问题单也要检查。
        if (formal && Boolean.TRUE.equals(db.queryForObject("""
                SELECT COUNT(*)>0 FROM aqp_trial t JOIN aqp_protected p
                ON p.case_id=t.spec->>'$.caseId' AND p.revision=t.spec->>'$.revision'
                WHERE t.trial_id=?
                """,Boolean.class,trialId))) invalidate();
    }

    /**
     * 更新必测修订并保留替换证据。
     *
     * <p>只允许同一题向前升级。保留原始试次和原报告，用变更流水解释现在的义务来源。</p>
     *
     * @param change 用例修订替换申请
     * @param replacement 替换后的用例修订
     * @param member 执行操作的认证账号
     * @throws com.ai.aqp.exception.EvaluationException 操作者无审核资格、替代项并非同题后续修订，或旧版未审核、已被替代时
     */
    public void replace(Replacement change,CaseItem replacement,Member member) {
        String actor=member.name();
        var old=change.oldRef();
        String id=old.caseId().toString();
        if (!member.reviewer() || !old.caseId().equals(replacement.caseId())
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
        // 替换问题单中的必测修订，并标记待复核，历史批次中已经冻结的题目保持不变。
        var affected=db.queryForList("""
                SELECT issue_id FROM aqp_issue WHERE JSON_CONTAINS(required_items,
                JSON_OBJECT('caseId',?,'revision',CAST(? AS UNSIGNED))) FOR UPDATE
                """,String.class,id,old.revision());
        for (String issue:affected) {
            var prior=PlanCodec.decode(db.queryForObject("SELECT required_items FROM aqp_issue WHERE issue_id=?",
                    String.class,issue),CaseItem[].class);
            var next=Arrays.stream(prior).map(i->Ref.of(i).equals(old)?replacement:i).toList();
            db.update("UPDATE aqp_issue SET required_items=?,pending='RECHECK' WHERE issue_id=?",PlanCodec.encode(next),issue);
        }
        // 非保护题的修订不应撤销无关候选。
        if (changed>0) invalidate();
    }

    /**
     * 沿替换链查找当前有效的用例修订。
     *
     * <p>历史报告可在换版之后首次归因，按审核链恢复当前必测版本，不回写旧答案。</p>
     *
     * @param ref 用例编号与修订号
     * @return 当前有效的用例修订
     * @throws com.ai.aqp.exception.EvaluationException 无法沿替代关系找到有效修订时
     */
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

    /**
     * 判断新修订是否与旧修订相同或存在获批替换链。
     *
     * @param old 原始用例修订
     * @param now 当前待核验的用例修订
     * @return 新修订是否与旧修订相同或存在获批替换链
     */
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
