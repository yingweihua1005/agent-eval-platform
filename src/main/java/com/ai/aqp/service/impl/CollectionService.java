package com.ai.aqp.service.impl;

import static com.ai.aqp.exception.EvaluationException.*;
import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.*;
import com.ai.aqp.dto.Workflow.*;
import com.ai.aqp.exception.EvaluationException;
import com.ai.aqp.repository.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 题库是唯一内容源。评测集、金标集和回归集仅保存有序引用，发布时一次性复制证据。 */
@Service
@RequiredArgsConstructor
public class CollectionService {
    private final CaseRevisionRepository cases;
    private final StandardRepository standards;
    private final ProjectRepository project;
    private final com.ai.aqp.service.AssetService assets;

    /** 目标集合与用例写入共用事务，代次过时则整次回滚。 */
    @Transactional
    public CaseItem create(Entry input,UUID key) {
        var saved=assets.save(input.item(),key);
        append(input.target(),List.of(saved));
        return saved;
    }

    /** 按目标草稿代次合并修订引用，重复引用只保留一次。 */
    @Transactional
    public void append(Destination dst,List<CaseItem> items) {
        if (dst==null || items.isEmpty()) return;
        var draft=groups().stream().filter(g->g.id().equals(dst.id())).findFirst()
                .orElseThrow(EvaluationException::missing).draft();
        if (draft.generation()!=dst.generation()) throw conflict("目标集合已更新，请重新预检");
        var refs=new ArrayList<>(draft.members());
        for (var item:items) if (!refs.contains(Ref.of(item))) refs.add(Ref.of(item));
        if (refs.size()>500) throw invalid("集合超过 500 题，未写入本批数据");
        save(dst.id(),new Draft(draft.title(),draft.kind(),refs,draft.generation()));
    }

    /** 核对新版审批状态，更新项目保护和正式草稿，必要时将旧版标为失效。 */
    @Transactional
    public void replace(Replacement change,String actor) {
        project.lock();
        var target=resolve(change.newRef());
        standards.check(List.of(target),true);
        project.replace(change,target,actor);
        // 只更新正式集合的工作草稿。探索集可以保留负例，历史快照和历史批次永不改写。
        // 在行锁内重读草稿并推进代次，阻止旧编辑窗口把已替代的成员写回。
        var drafts=db.query("SELECT id,draft FROM aqp_collection WHERE kind IN ('GOLD','REGRESSION') ORDER BY id FOR UPDATE",
                (r,n)->Map.entry(r.getString(1),List.of(PlanCodec.decode(r.getString(2),Ref[].class))));
        for (var row:drafts) {
            if (!row.getValue().contains(change.oldRef())) continue;
            var refs=row.getValue().stream().map(r->r.equals(change.oldRef())?change.newRef():r).toList();
            db.update("UPDATE aqp_collection SET draft=?,generation=generation+1 WHERE id=?",
                    PlanCodec.encode(refs),row.getKey());
        }
        if (standards.approved(resolve(change.oldRef()),true)) {
            standards.decide(change.oldRef(),actor,"APPROVED","EXPIRED",change.reason());
            standards.log(change.oldRef(),actor,"EXPIRED",change.reason());
        }
    }
    private final SuiteSnapshotRepository snapshots;
    private final JdbcTemplate db;

    /** 用题号和修订号读取精确版本，缺失时拒绝改用最新版。 */
    public CaseItem resolve(Ref r) {
        return cases.find(r.caseId(),r.revision()).orElseThrow(EvaluationException::missing);
    }

    /** 区分编辑人送审和独立审核，在事务内同时更新状态并追加意见。 */
    @Transactional
    public void review(Decision d, String actor) {
        project.lock();
        String remark = d.remark().strip();
        if ("SUBMIT".equals(d.action())) {
            if (!"evaluator".equals(actor)) throw invalid("仅编辑人可以送审");
            CaseSpec s = resolve(d.ref()).spec();
            if (!s.executable())
                throw invalid("请先设置至少一项可执行标准");
            try {
                standards.submit(d.ref(),actor,remark);
            } catch (DuplicateKeyException ex) {
                throw conflict("修订已送审。退回或过期后请另存新修订");
            }
            standards.log(d.ref(),actor,"PENDING",remark);
            return;
        }
        if (!"reviewer".equals(actor)) throw invalid("请使用独立审核账号 reviewer");
        String state = switch (d.action()) {
            case "APPROVE" -> "APPROVED";
            case "REJECT" -> "REJECTED";
            case "EXPIRE" -> "EXPIRED";
            default -> throw invalid("未知审核动作");
        };
        // 撤销只允许从已批准状态发起，通过与退回只能处理待审修订。
        standards.decide(d.ref(),actor,state.equals("EXPIRED") ? "APPROVED" : "PENDING",state,remark);
        standards.log(d.ref(),actor,state,remark);
    }

    /** 同一集合内不能混入同一题的多个修订。 */
    private List<CaseItem> members(List<Ref> refs) {
        if (refs.stream().map(Ref::caseId).distinct().count()!=refs.size()) throw invalid("同题只允许选择一个修订");
        return refs.stream().map(this::resolve).toList();
    }

    /** 代次为零时创建集合，否则按代次、类型和标题比对后更新成员。 */
    @Transactional
    public UUID save(UUID id,Draft draft) {
        if (draft.title().strip().length()>65) throw invalid("集合名称不能超过 65 个字符");
        if (draft.members().size()>500) throw invalid("集合不能超过 500 题");
        members(draft.members());
        String json = PlanCodec.encode(draft.members());
        if (draft.generation()==0) {
            try {
                db.update("INSERT INTO aqp_collection(id,kind,title,draft) VALUES(?,?,?,?)",
                        id.toString(),draft.kind(),draft.title().strip(),json);
            } catch (DuplicateKeyException duplicate) {
                throw conflict("集合已创建，请刷新后修改草稿");
            }
        } else if (db.update("""
                UPDATE aqp_collection SET draft=?,generation=generation+1
                WHERE id=? AND generation=? AND kind=? AND title=?
                """,json,id.toString(),draft.generation(),draft.kind(),draft.title())!=1) {
            throw conflict("草稿已被其他窗口修改，请重新核对");
        }
        return id;
    }

    /** 加载当前可编辑草稿及其历次冻结快照，供选测和追溯。 */
    public List<Group> groups() {
        return db.query("SELECT * FROM aqp_collection ORDER BY created_at DESC,id", (r,n) -> {
            String id = r.getString("id");
            var draft = new Draft(r.getString("title"),r.getString("kind"),
                    List.of(PlanCodec.decode(r.getString("draft"),Ref[].class)),r.getInt("generation"));
            return new Group(UUID.fromString(id),draft,db.query("""
                    SELECT v.version_no,s.snapshot_id,s.title,s.items FROM aqp_version v
                    JOIN aqp_suite_snapshot s ON s.snapshot_id=v.snapshot_id
                    WHERE collection_id=? ORDER BY version_no DESC
                    """,(row,j)->new Version(row.getInt(1), new SuiteSnapshot(row.getString(2),row.getString(3),
                    List.of(PlanCodec.decode(row.getString(4),CaseItem[].class)))),id));
        });
    }

    /** 锁内重读草稿并校验代次，冻结成员内容、分配版本号并推进草稿代次。 */
    @Transactional
    public SuiteSnapshot publish(UUID id,int generation,UUID key) {
        project.lock();
        String group = id.toString();
        Draft draft = db.query("SELECT * FROM aqp_collection WHERE id=? FOR UPDATE",
                (r,n)->new Draft(r.getString("title"),r.getString("kind"),
                        List.of(PlanCodec.decode(r.getString("draft"),Ref[].class)),r.getInt("generation")),
                group).stream().findFirst().orElseThrow(EvaluationException::missing);
        if (draft.generation()!=generation) throw conflict("草稿已变化，请重新核对");
        if (draft.members().isEmpty()) throw invalid("空集合只能保存草稿");
        List<CaseItem> items = members(draft.members());
        // 探索集可以保留未审核样本。金标集和回归集须逐题通过审核，回归集还要扩展项目保护范围。
        if (!"DATA".equals(draft.kind())) standards.check(items,true);
        if ("REGRESSION".equals(draft.kind())) project.extend(items);
        Integer next = db.queryForObject("SELECT COALESCE(MAX(version_no),0)+1 FROM aqp_version WHERE collection_id=?",
                Integer.class,group);
        String title = draft.title();
        if (title.length()>65) throw invalid("集合名称不能超过 65 个字符");
        var snap = new SuiteSnapshot(key.toString(),title+" v"+next,items);
        try {
            snapshots.insert(snap);
        } catch (DuplicateKeyException duplicate) {
            throw conflict("冻结请求已提交，请刷新后检查版本");
        }
        db.update("INSERT INTO aqp_version VALUES(?,?,?)",snap.id(),group,next);
        db.update("UPDATE aqp_collection SET generation=generation+1 WHERE id=?",group);
        return snap;
    }
}
