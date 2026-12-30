package com.ai.aqp.service.impl;

import com.ai.aqp.security.Member;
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

/**
 * 管理题目录入、修订审批和题集草稿，将已选修订发布为固定快照。
 *
 * <p>题库是唯一内容源。评测集、金标集和回归测试集仅保存有序引用，发布时一次性复制证据。</p>
 */
@Service
@RequiredArgsConstructor
public class CollectionService {
    private final CaseRevisionRepository cases;
    private final StandardRepository standards;
    private final ProjectRepository project;
    private final com.ai.aqp.service.AssetService assets;

    /**
     * 创建用例并按需加入题集。
     *
     * <p>目标集合与用例写入共用事务，代次过时则整次回滚。</p>
     *
     * @param input 录入用例及可选归集目标
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @return 保存后的用例及修订号
     */
    @Transactional
    public CaseItem create(Entry input,UUID key) {
        var saved=assets.save(input.item(),key);
        append(input.target(),List.of(saved));
        return saved;
    }

    /**
     * 向指定草稿追加用例。
     *
     * <p>按目标草稿代次合并修订引用，重复引用只保留一次。</p>
     *
     * @param dst 待追加用例的题集和预期版本
     * @param items 按提交顺序排列的用例
     * @throws com.ai.aqp.exception.EvaluationException 集合不存在、预检后已变化或追加后超过 500 题时
     */
    @Transactional
    public void append(Destination dst,List<CaseItem> items) {
        if (dst==null || items.isEmpty()) return;
        var draft=groups().stream().filter(g->g.id().equals(dst.id())).findFirst()
                .orElseThrow(EvaluationException::missing).draft();
        if (draft.generation()!=dst.generation()) throw conflict("目标集合已更新，请重新预检");
        var refs=new ArrayList<>(draft.members());
        for (var item:items) if (!refs.contains(Ref.of(item))) refs.add(Ref.of(item));
        if (refs.size()>500) throw invalid("集合超过 500 题，未写入本批数据");
        // 即使所有引用已经存在也会保存草稿并推进代次，保存时还会拒绝同题不同修订。
        save(dst.id(),new Draft(draft.title(),draft.kind(),refs,draft.generation()));
    }

    /**
     * 登记审核通过的修订替换。
     *
     * <p>核对新版审批状态，更新项目保护和正式草稿，必要时将旧版标为失效。</p>
     *
     * @param change 用例修订替换申请
     * @param member 执行操作的认证账号
     */
    @Transactional
    public void replace(Replacement change,Member member) {
        String actor=member.name();
        project.lock();
        var target=resolve(change.newRef());
        standards.check(List.of(target),true);
        project.replace(change,target,member);
        // 只更新正式集合的工作草稿。探索集可以保留负例，历史快照和历史批次永不改写。
        // 在行锁内重读草稿并推进代次，阻止旧编辑窗口把已替代的成员写回。
        var drafts=db.query("SELECT collection_id,draft FROM aqp_collection WHERE kind IN ('GOLD','REGRESSION') ORDER BY collection_id FOR UPDATE",
                (r,n)->Map.entry(r.getString(1),List.of(PlanCodec.decode(r.getString(2),Ref[].class))));
        for (var row:drafts) {
            if (!row.getValue().contains(change.oldRef())) continue;
            var refs=row.getValue().stream().map(r->r.equals(change.oldRef())?change.newRef():r).toList();
            db.update("UPDATE aqp_collection SET draft=?,generation=generation+1 WHERE collection_id=?",
                    PlanCodec.encode(refs),row.getKey());
        }
        // 已批准的旧修订要同步失效并写审核记录，已退回或过期的修订保留原审核结论。
        if (standards.approved(resolve(change.oldRef()),true)) {
            standards.decide(change.oldRef(),actor,"APPROVED","EXPIRED",change.reason());
            standards.log(change.oldRef(),actor,"EXPIRED",change.reason());
        }
    }
    private final SuiteSnapshotRepository snapshots;
    private final JdbcTemplate db;

    /**
     * 解析修订引用对应的用例内容。
     *
     * <p>用题号和修订号读取精确版本，缺失时拒绝改用最新版。</p>
     *
     * @param r 要解析的用例修订
     * @return 修订引用对应的用例内容
     */
    public CaseItem resolve(Ref r) {
        return cases.find(r.caseId(),r.revision()).orElseThrow(EvaluationException::missing);
    }

    /**
     * 根据审核动作变更用例状态。
     *
     * <p>区分编辑人送审和独立审核，在事务内同时更新状态并追加意见。</p>
     *
     * @param d 用例审核决定
     * @param member 执行操作的认证账号
     * @throws com.ai.aqp.exception.EvaluationException 操作者身份不符、判据不完整、审核动作无效或修订状态不允许该操作时
     */
    @Transactional
    public void review(Decision d, Member member) {
        String actor=member.name();
        project.lock();
        String remark = d.remark().strip();
        if(!"EXPIRE".equals(d.action()) && standards.expired(resolve(d.ref()),true))
            throw conflict("修订已停用或到期，请核对后另存");
        if ("SUBMIT".equals(d.action())) {
            if (!member.editor()) throw invalid("仅编辑人可以送审");
            CaseSpec s = resolve(d.ref()).spec();
            if (!s.executable())
                throw invalid("请先设置至少一项可执行标准");
            try {
                // 同一修订只能首次送审，退回或失效后须以新修订重新进入审核。
                standards.submit(d.ref(),actor,remark);
            } catch (DuplicateKeyException ex) {
                throw conflict("修订已送审。退回或过期后请另存新修订");
            }
            standards.log(d.ref(),actor,"PENDING",remark);
            return;
        }
        if (!member.reviewer()) throw invalid("请使用独立审核账号");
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

    /**
     * 加载按引用顺序排列的用例。
     *
     * <p>同一集合内不能混入同一题的多个修订。</p>
     *
     * @param refs 按目标顺序排列的用例修订引用
     * @return 按引用顺序排列的用例
     * @throws com.ai.aqp.exception.EvaluationException 同一题目选入多个修订或引用的修订不存在时
     */
    private List<CaseItem> members(List<Ref> refs) {
        if (refs.stream().map(Ref::caseId).distinct().count()!=refs.size()) throw invalid("同题只允许选择一个修订");
        return refs.stream().map(this::resolve).toList();
    }

    /**
     * 保存题集草稿。
     *
     * <p>代次为零时创建集合，否则按代次、类型和标题比对后更新成员。</p>
     *
     * @param id 题集编号
     * @param draft 题集内容及编辑版本
     * @return 新建或更新的题集编号
     * @throws com.ai.aqp.exception.EvaluationException 集合名称或题数超限、创建冲突或其他窗口已更新草稿时
     */
    @Transactional
    public UUID save(UUID id,Draft draft) {
        if (draft.title().strip().length()>65) throw invalid("集合名称不能超过 65 个字符");
        if (draft.members().size()>500) throw invalid("集合不能超过 500 题");
        members(draft.members());
        String json = PlanCodec.encode(draft.members());
        // 新建时保存去掉首尾空白的标题。编辑只能更新成员，原始标题、类型和代次都作为并发更新条件。
        if (draft.generation()==0) {
            try {
                db.update("INSERT INTO aqp_collection(collection_id,kind,title,draft) VALUES(?,?,?,?)",
                        id.toString(),draft.kind(),draft.title().strip(),json);
            } catch (DuplicateKeyException duplicate) {
                throw conflict("集合已创建，请刷新后修改草稿");
            }
        } else if (db.update("""
                UPDATE aqp_collection SET draft=?,generation=generation+1
                WHERE collection_id=? AND generation=? AND kind=? AND title=?
                """,json,id.toString(),draft.generation(),draft.kind(),draft.title())!=1) {
            throw conflict("草稿已被其他窗口修改，请重新核对");
        }
        return id;
    }

    /**
     * 列出题集草稿和发布历史。
     *
     * <p>加载当前可编辑草稿及其历次冻结快照，供选测和追溯。</p>
     *
     * @return 题集草稿和发布历史
     */
    public List<Group> groups() {
        return db.query("SELECT * FROM aqp_collection ORDER BY created_at DESC,collection_id", (r,n) -> {
            String id = r.getString("collection_id");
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

    /**
     * 发布指定代次的草稿。
     *
     * @param id 题集编号
     * @param generation 页面读取到的题集代次
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @return 发布后生成的固定题集
     * @throws com.ai.aqp.exception.EvaluationException 草稿不存在、为空、名称过长、版本已变化或冻结请求已提交时
     */
    @Transactional
    public SuiteSnapshot publish(UUID id,int generation,UUID key) {
        project.lock();
        String group = id.toString();
        Draft draft = db.query("SELECT * FROM aqp_collection WHERE collection_id=? FOR UPDATE",
                (r,n)->new Draft(r.getString("title"),r.getString("kind"),
                        List.of(PlanCodec.decode(r.getString("draft"),Ref[].class)),r.getInt("generation")),
                group).stream().findFirst().orElseThrow(EvaluationException::missing);
        if (draft.generation()!=generation) throw conflict("草稿已变化，请重新核对");
        if (draft.members().isEmpty()) throw invalid("空集合只能保存草稿");
        List<CaseItem> items = members(draft.members());
        // 探索集可以保留未审核样本。金标集和回归测试集须逐题通过审核，回归测试集还要扩展项目保护范围。
        if(items.stream().anyMatch(i->standards.expired(i,true))) throw conflict("停用或过期修订不能冻结");
        if (!"DATA".equals(draft.kind())) standards.check(items,true);
        if ("REGRESSION".equals(draft.kind())) project.extend(items);
        // 持有集合行锁时分配下一个发布版本。发布后递增草稿代次，旧窗口不能继续按原代次发布。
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
        db.update("INSERT INTO aqp_version(snapshot_id,collection_id,version_no) VALUES(?,?,?)",snap.id(),group,next);
        db.update("UPDATE aqp_collection SET generation=generation+1 WHERE collection_id=?",group);
        return snap;
    }
}
