package com.ai.aqp.service.impl;

import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.*;
import com.ai.aqp.dto.Workflow.*;
import com.ai.aqp.exception.EvaluationException;
import com.ai.aqp.repository.*;
import com.ai.aqp.service.AssetService;
import com.ai.aqp.service.RunService;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import static com.ai.aqp.exception.EvaluationException.*;

/** 问题单记录必测修订与验证批次，状态从实际执行结果推导，不接受前端指定通过。 */
@Service
@RequiredArgsConstructor
public class IssueService {
    private final JdbcTemplate db;
    private final LineageRepository lineage;
    private final ProjectRepository project;
    private final RunService runs;
    private final com.ai.aqp.service.RunPlanner planner;
    private final AssetService assets;
    private final CollectionService collections;
    private final StandardRepository standards;
    private final SuiteSnapshotRepository snapshots;

    /** 仅为明确失败的试次建立问题，复用同源问题并保存原始判据和当前必测范围。 */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public UUID open(OpenIssue input) {
        project.lock();
        UUID id = input.trialId();
        String runId = lineage.runOf(id);
        var row = runs.evidence(id);
        if (row.result()==null || !"FAIL".equals(row.result().verdict()))
            throw invalid("仅已确认的业务失败可转问题，执行异常请先核账");
        String root = lineage.list(runId).stream().filter(x->x.trialId().equals(id.toString()))
                .findFirst().orElseThrow().root();
        // 单独复测继承 root。问题复验为独立计划，通过执行批次与原问题关联。
        // 同一原试次同时转问题时串行读取，避免两次保存临时用例。
        db.queryForObject("SELECT trial_id FROM aqp_trial WHERE trial_id=? FOR UPDATE",String.class,root);
        var existing = db.queryForList("""
                SELECT id FROM aqp_issue WHERE root_id=?
                UNION SELECT issue_id FROM aqp_issue_run WHERE phase IN ('VERIFY','RULE') AND run_id IN (?,?)
                """,String.class,root,runId,lineage.runOf(UUID.fromString(root)));
        if (existing.isEmpty()) existing=db.queryForList(
                "SELECT issue_id FROM aqp_incident WHERE trial_id=? ORDER BY issue_id",String.class,id.toString());
        // 不同批次的同题同修订可能都先失败，再由两个人分别归因。项目锁下只建一张主问题单。
        if (existing.isEmpty() && row.item().caseId()!=null) existing=db.queryForList("""
                SELECT id FROM aqp_issue WHERE required_items->>'$[0].caseId'=?
                AND required_items->>'$[0].revision'=? ORDER BY created_at,id LIMIT 1
                """,String.class,row.item().caseId().toString(),String.valueOf(row.item().revision()));
        if (!existing.isEmpty()) {
            // 先复测、后建单时，本次失败可能早于原单，补记事实但不能把旧结果当作新复发。
            String issue=existing.getFirst();
            db.update("""
                    INSERT INTO aqp_incident(issue_id,trial_id) VALUES(?,?)
                    ON DUPLICATE KEY UPDATE trial_id=trial_id
                    """,issue,id.toString());
            return UUID.fromString(issue);
        }
        var required = new ArrayList<CaseItem>();
        var item = row.item();
        if (item.caseId()==null) item = assets.save(item,UUID.randomUUID());
        // 临时题先固化为可追溯的修订，当前必测范围再沿批准的替代链更新。
        required.add(collections.resolve(project.effective(Ref.of(item))));
        for (Ref ref : input.related()) required.add(collections.resolve(project.effective(ref)));
        if (required.stream().map(CaseItem::caseId).distinct().count()!=required.size())
            throw invalid("原题已自动纳入，请勿重复关联");
        UUID issue = UUID.randomUUID();
        db.update("""
                INSERT INTO aqp_issue(id,root_id,origin_trial,owner_name,cause,required_items,original_items)
                VALUES(?,?,?,?,?,?,?)
                """,issue.toString(),root,id.toString(),input.owner().strip(),input.cause().strip(),PlanCodec.encode(required),
                PlanCodec.encode(originals(item,input.related())));
        db.update("INSERT INTO aqp_incident VALUES(?,?)",issue.toString(),id.toString());
        return issue;
    }

    /** 保留归因时的原始修订，供后续区分产品修复和判据纠错。 */
    private List<CaseItem> originals(CaseItem origin,List<Ref> related) {
        var result=new ArrayList<CaseItem>();
        result.add(origin);
        for (Ref ref:related) result.add(collections.resolve(ref));
        return result;
    }

    /** 质检转正仍是草稿。立刻创建可追溯的原单，人工批准后才允许正式复验。 */
    @Transactional
    public void promoted(Promotion p,CaseItem item,String run) {
        var trial=lineage.list(run).getFirst().trialId();
        var reason=p.reason().strip();
        db.update("""
                INSERT INTO aqp_issue(id,root_id,origin_trial,owner_name,cause,required_items,source_id,original_items)
                VALUES(?,?,?,'质检组',?,?,?,?)
                """,UUID.randomUUID().toString(),trial,trial,reason.substring(0,Math.min(512,reason.length())),
                PlanCodec.encode(List.of(item)),p.sourceId().toString(),PlanCodec.encode(List.of(item)));
    }

    /** 按创建时间倒序查询问题，并从实际执行记录推导进度。 */
    @Transactional(readOnly=true)
    public List<Issue> list() {
        return db.queryForList("SELECT id FROM aqp_issue ORDER BY created_at DESC",String.class)
                .stream().map(this::read).toList();
    }

    /** 结合最新验证、构建回执、复发事件和审核有效性计算问题当前状态。 */
    private Issue read(String id) {
        var steps = db.query("""
                SELECT v.seq,v.run_id,v.phase,v.fix_ref,r.status,v.actor,v.source_trial,
                    COUNT(t.trial_id) planned,
                    SUM(CASE WHEN t.status='DONE' AND t.result->>'$.verdict'='PASS' THEN 1 ELSE 0 END) passed
                FROM aqp_issue_run v JOIN aqp_run r USING(run_id) JOIN aqp_trial t USING(run_id)
                WHERE v.issue_id=? GROUP BY v.seq,v.run_id,v.phase,v.fix_ref,r.status ORDER BY v.seq DESC
                """,(r,n)->new Step(r.getLong(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),
                        "DONE".equals(r.getString(5)) && r.getInt(8)>0 && r.getInt(8)==r.getInt(9),r.getString(6),r.getString(7)),id);
        return db.query("SELECT * FROM aqp_issue WHERE id=?", (r,n)->{
            var items = List.of(PlanCodec.decode(r.getString("required_items"),CaseItem[].class));
            var original=r.getString("original_items")==null ? List.<CaseItem>of() :
                    List.of(PlanCodec.decode(r.getString("original_items"),CaseItem[].class));
            var events=project.events(id);
            String baseline=baseline(r.getString("origin_trial"),events);
            String state="待修复复测";
            if (!steps.isEmpty()) {
                Step last = steps.getFirst();
                if (!Set.of("DONE","CANCELLED").contains(last.status())) state="执行中";
                else if (last.passed()) {
                    var detail=runs.detail(UUID.fromString(last.runId()));
                    var actual=detail.run().plan().request().items();
                    if (last.actor()==null || !verified(detail)) state="缺少构建回执";
                    else if (!actual.containsAll(items) || items.stream().anyMatch(i->!standards.approved(i,false))) state="审核已失效";
                    else if ("RULE".equals(last.phase())) state="判据纠错待入集";
                    else if ("VERIFY".equals(last.phase())) state="待沉淀回归";
                    else state=db.queryForList("SELECT decision FROM aqp_report_review WHERE run_id=?",
                            String.class,last.runId()).stream().findFirst()
                            .map(d->"HOLD".equals(d)?"复核阻断":"待观察").orElse("待发布复核");
                } else if ("FULL".equals(last.phase()) && ownItemsPassed(last,items)) {
                    // 本单题全部通过而另一保护题失败，应阻断全量，不把失败归给本单。
                    state="其他保护项阻断";
                } else state="待继续修复";
            }
            boolean active="执行中".equals(state);
            // 运行期间优先展示执行进度。结束后还要检查换版、复发和撤审，旧通过记录不能覆盖新问题。
            if (!active) {
                if ("RECHECK".equals(r.getString("pending"))) state="换版待复验";
                else if ("RELAPSE".equals(r.getString("pending"))) state="待继续修复";
                else if (("待发布复核".equals(state)||"待观察".equals(state))
                        && !project.current(steps.getFirst().runId())) state="需核对最新全量";
                if (items.stream().anyMatch(i->standards.expired(i,false))) state="审核已失效";
            }
            return new Issue(UUID.fromString(id),r.getString("origin_trial"),r.getString("owner_name"),
                    r.getString("cause"),items,state,steps,events,r.getString("source_id"),original,baseline);
        },id).stream().findFirst().orElseThrow(EvaluationException::missing);
    }

    /** 全量失败时单独核对本单，每个必测修订都须有匹配构建的可信通过记录。 */
    private boolean ownItemsPassed(Step step,List<CaseItem> required) {
        if (!"DONE".equals(step.status()) || step.actor()==null) return false;
        var run=runs.detail(UUID.fromString(step.runId()));
        return !required.isEmpty() && required.stream().allMatch(item->run.trials().stream().anyMatch(t->
                item.equals(t.item()) && t.result()!=null && "PASS".equals(t.result().verdict())
                && run.run().plan().accepts(t.result().trace())));
    }

    /** 只有真实回执可以充当产品修复的前后版本证据，文本标识不参与判定。 */
    private String baseline(String origin,List<Incident> events) {
        var id=UUID.fromString(events.isEmpty()?origin:events.getFirst().trialId());
        var row=runs.evidence(id);
        var t=row.result()==null ? null : row.result().trace();
        return t!=null && t.receipt()!=null && t.trusted(t.receipt().build()) ? t.receipt().build() : "";
    }

    /** 不允许退回同一问题已经失败过的制品后冒充新修复。 */
    private boolean failedOnBuild(String issue,String build) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM aqp_trial t JOIN aqp_incident i USING(trial_id)
                    WHERE i.issue_id=? AND t.result->>'$.trace.receipt.build'=?)
                """,Boolean.class,issue,build));
    }

    /** 要求存在试次且每次都有匹配计划构建的可信隔离回执。 */
    private boolean verified(RunDetail detail) {
        var plan=detail.run().plan();
        return !detail.trials().isEmpty() && detail.trials().stream().allMatch(t ->
                t.result()!=null && plan.accepts(t.result().trace()));
    }

    /** 项目中未履行的复验义务不能被另开的全绿批次冲掉。其他原单的历史全量可由同构建、同修订的新全量接续。 */
    public List<String> blockers(RunPlan candidate) {
        List<String> result=new ArrayList<>();
        for (var i:list()) {
            if (Set.of("待发布复核","待观察","需核对最新全量").contains(i.state())
                    && candidate.request().items().containsAll(i.items())) {
                var plan=runs.detail(UUID.fromString(i.steps().getFirst().runId())).run().plan();
                if (plan.build().equals(candidate.build()) && plan.agentPort()==candidate.agentPort() && java.util.Objects.equals(plan.environment(),candidate.environment())) continue;
            }
            result.add(i.id()+" · "+i.state());
        }
        return result;
    }

    /** 锁住问题后重读最后一次验证。两个窗口提交相同意图只派发一次，不同意图要求刷新。 */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public RunReceipt advance(UUID issueId,String mode,Action action,UUID key,String actor) {
        boolean full="regress".equals(mode), correction="correct".equals(mode);
        if (correction && !"reviewer".equals(actor)) throw invalid("只有审核人可确认判据纠错");
        project.lock();
        String id = issueId.toString();
        if (db.queryForList("SELECT id FROM aqp_issue WHERE id=? FOR UPDATE",String.class,id).isEmpty()) throw missing();
        Issue issue = read(id);
        String phase=full?"FULL":correction?"RULE":"VERIFY";
        var previous = db.queryForList("""
                SELECT r.run_id FROM aqp_run r JOIN aqp_issue_run v USING(run_id)
                WHERE r.intent_key=? AND v.issue_id=? AND v.phase=? AND v.fix_ref=?
                """,String.class,key.toString(),id,phase,action.fix().strip());
        if (!previous.isEmpty()) {
            var submitted=runs.detail(UUID.fromString(previous.getFirst())).run().plan().request();
            if((!full || action.versionId()!=null) && !Objects.equals(submitted.versionId(),action.versionId()))
                throw conflict("同一提交编号对应不同验证版本");
            return new RunReceipt(previous.getFirst());
        }
        Step last = issue.steps().isEmpty() ? null : issue.steps().getFirst();
        if (action.expectedSeq()!=(last==null?0L:last.seq()) || issue.state().equals("执行中"))
            throw conflict("问题已更新或正在执行，请刷新后重试");
        standards.check(issue.items(),true);
        List<CaseItem> items = issue.items();
        // 原判据被改动时，强制走独立纠错，不能把改题当成产品修复。
        UUID version=action.versionId();
        if (correction && version!=null)throw conflict("判据纠错不允许同时更换部署");
        if (!full) {
            if (issue.original().isEmpty()) throw conflict("历史原判据不完整，请重建可追溯问题");
            boolean changed=!issue.original().equals(items);
            if (correction && !items.stream().map(Ref::of).toList().equals(action.expectedItems()))
                throw conflict("审核依据已变化，请重新核对每道题的修订");
            if (changed!=correction) throw conflict(changed?"判据已变化，请由审核人确认纠错":"原标准未变，不能按判据纠错");
            // 产品修复须换用可核验的新制品，排除原失败版本和本问题历史上失败过的版本。
            if (!correction && version!=null) {
                // 同一制品的配置修复必须有真实变化。改名、换端口及重新冻结不构成修复。
                var chosen=planner.verified(version);
                var originalTrial=runs.evidence(UUID.fromString(issue.origin()));
                var trace=originalTrial.result().trace();
                if(trace==null || trace.receipt()==null || !trace.trusted(trace.receipt().build())
                        || trace.receipt().snapshot()==null)throw conflict("缺少原始失败的真实版本回执");
                var prior=PlanCodec.decode(trace.receipt().snapshot(),com.fasterxml.jackson.databind.JsonNode.class);
                var next=com.ai.aqp.service.FrozenTargets.profile(chosen.manifest());
                if(!Objects.equals(prior.get("environment"),next.get("environment")) ||
                        !Objects.equals(prior.get("permissions"),next.get("permissions")) ||
                        !Objects.equals(prior.get("ledger"),next.get("ledger")))
                    throw conflict("隔离域、权限或账本变化，不能作为同条件修复");
                if(trace.receipt().build().equals(next.path("build").asText()))
                    com.ai.aqp.service.FrozenTargets.profile(trace.receipt().snapshot());
                var coverage=DuelCoverage.inspect(DuelCoverage.differences(trace.receipt().snapshot(),chosen.manifest()),
                        new RunRequest(items,1,null,List.of(),null));
                if(!coverage.sufficient())throw conflict("修复验证缺少必要判据："+String.join("、",coverage.uncovered()));
                if(prior.equals(next) || issue.events().stream().anyMatch(event->{
                    var failure=runs.evidence(UUID.fromString(event.trialId())).result().trace();
                    return failure!=null && failure.receipt()!=null &&
                            chosen.manifest().equals(failure.receipt().snapshot());
                }))throw conflict("该配置已产生失败，只允许复现。请选择修复后的新版本");
            } else if (!correction && (issue.baselineBuild().isBlank() || !runs.target().build().matches("[0-9a-f]{64}")
                    || issue.baselineBuild().equals(runs.target().build()) || failedOnBuild(id,runs.target().build())))
                throw conflict("缺少可核验的不同构建。原构建请使用报告中的单项复测");
        }
        UUID snapshot = null;
        if (full) {
            if (last==null || !Set.of("待沉淀回归","判据纠错待入集","其他保护项阻断","复核阻断").contains(issue.state()) || !last.fix().equals(action.fix().strip()))
                throw conflict("必须按原标准完整复验通过，修复标识不可变");
            RunPlan verified = runs.detail(UUID.fromString(last.runId())).run().plan();
            if(version!=null && !version.equals(verified.request().versionId()))
                throw conflict("沉淀回归必须沿用复验版本");
            version=verified.request().versionId();
            if(!planner.current(verified))throw conflict("靶场或配置发生变化，请重新验证");
            // 合并基线与本次复验题。遇到同一题的不同修订须先完成审核替换，不能自动取较新版本。
            var merged = new LinkedHashMap<UUID,CaseItem>();
            if (action.base()!=null) {
                if (!"REGRESSION".equals(standards.kind(action.base()))) throw invalid("请选择已发布的回归基线");
                var base = snapshots.find(action.base()).orElseThrow(EvaluationException::missing);
                base.items().forEach(x->merged.put(x.caseId(),x));
            } else {
                project.protectedItems().forEach(x->merged.put(x.caseId(),x));
            }
            for (CaseItem x : items) {
                var prior = merged.putIfAbsent(x.caseId(),x);
                if (prior!=null && !prior.equals(x)) throw conflict("同题修订冲突，请先人工复核回归范围");
            }
            if (project.protectedItems().stream().anyMatch(x->!x.equals(merged.get(x.caseId()))))
                throw conflict("所选基线缺少项目保护项，请改用当前项目保护清单");
            // 同一问题再次回归不能用更小的基线绕过上次失败的保护项。
            var priorFull=issue.steps().stream().filter(s->"FULL".equals(s.phase())).findFirst();
            if (priorFull.isPresent()) {
                var protectedItems=runs.detail(UUID.fromString(priorFull.get().runId())).run().plan().request().items();
                for (var old : protectedItems) {
                    if (!project.successor(old,merged.get(old.caseId())))
                        throw conflict("所选版本缺少历史保护项或修订不一致，请保留上次全量范围");
                }
            }
            items=List.copyOf(merged.values());
            if (items.size()>500) throw invalid("合并后超过 500 题，不能无提示缩小回归范围");
            var refs=items.stream().map(Ref::of).toList();
            var draft=new Draft("问题回归 "+id.substring(0,8),"REGRESSION",refs,0);
            UUID collection=collections.save(UUID.randomUUID(),draft);
            snapshot=UUID.fromString(collections.publish(collection,1,UUID.randomUUID()).id());
        }
        var req = new RunRequest(items,1,null,List.of(),snapshot,null,null,version);
        var receipt = runs.submit(new RunSubmission(req,runs.preview(req).planDigest()),key);
        // 复验与关联题可来自不同批次，以每一条实际试次关联，禁止伪造统一父批次。
        String source=null;
        if (!full) {
            String parent=last==null?lineage.runOf(UUID.fromString(issue.origin())):last.runId();
            var previousTrials=runs.detail(UUID.fromString(parent)).trials();
            // 一次取回各题最后的失败，避免随历史事件数逐条查库。
            var recent=new HashMap<String,String>();
            db.query("""
                    SELECT t.spec->>'$.caseId',t.trial_id FROM aqp_incident e JOIN aqp_trial t USING(trial_id)
                    WHERE e.issue_id=? ORDER BY t.completed_at DESC,t.position_no,t.trial_id
                    """,(org.springframework.jdbc.core.RowCallbackHandler) r -> {
                        recent.putIfAbsent(r.getString(1),r.getString(2));
                    },id);
            var slots=lineage.list(receipt.runId());
            for (int n=0;n<items.size();n++) {
                var item=items.get(n);
                var prior=previousTrials.stream().filter(t->Objects.equals(t.item().caseId(),item.caseId()))
                        .map(TrialDetail::id).findFirst().orElse(null);
                // 优先接续该题最近一次实败。跨集合复发可能晚于上次正式复验。
                if (n==0 && last==null) prior=issue.origin();
                prior=recent.getOrDefault(item.caseId().toString(),prior);
                if (n==0) source=prior;
                if (prior!=null) lineage.inherit(slots.get(n).trialId(),prior);
            }
            db.update("UPDATE aqp_issue SET pending=NULL WHERE id=?",id);
        }
        db.update("INSERT INTO aqp_issue_run(run_id,issue_id,phase,fix_ref,actor,source_trial) VALUES(?,?,?,?,?,?)",
                receipt.runId(),id,phase,action.fix().strip(),actor,source);
        return receipt;
    }
}
