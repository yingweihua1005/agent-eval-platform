package com.ai.aqp.service.impl;

import com.ai.aqp.security.Member;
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

/**
 * 从失败试次或质检样本建立问题单，跟踪复现和修复验证，计算未解决的阻碍项。
 *
 * <p>问题单记录必测修订与验证批次，状态从实际执行结果推导，不接受前端指定通过。</p>
 */
@Service
@RequiredArgsConstructor
public class IssueService {
    private final com.ai.aqp.client.TargetFleet fleet;
    private final JdbcTemplate db;
    private final CaseCatalog catalog;
    private final LineageRepository lineage;
    private final ProjectRepository project;
    private final RunService runs;
    private final com.ai.aqp.service.RunPlanner planner;
    private final AssetService assets;
    private final CollectionService collections;
    private final StandardRepository standards;
    private final SuiteSnapshotRepository snapshots;

    /**
     * 从失败试次登记问题。
     *
     * <p>仅为明确失败的试次建立问题，复用同源问题并保存原始判据和当前必测范围。</p>
     *
     * @param input 原判为 FAIL 的试次和需要一并验证的关联题目
     * @return 新建或复用的问题编号
     * @throws com.ai.aqp.exception.EvaluationException 试次最终结论不是 FAIL、指定修订不存在或原题与关联题中有重复题号时
     */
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
                SELECT issue_id FROM aqp_issue WHERE root_id=?
                UNION SELECT issue_id FROM aqp_issue_run WHERE phase IN ('VERIFY','RULE') AND run_id IN (?,?)
                """,String.class,root,runId,lineage.runOf(UUID.fromString(root)));
        if (existing.isEmpty()) existing=db.queryForList(
                "SELECT issue_id FROM aqp_incident WHERE trial_id=? ORDER BY issue_id",String.class,id.toString());
        // 不同批次的同题同修订可能都先失败，再由两个人分别归因。项目锁下只建一张主问题单。
        if (existing.isEmpty() && row.item().caseId()!=null) existing=db.queryForList("""
                SELECT issue_id FROM aqp_issue WHERE required_items->>'$[0].caseId'=?
                AND required_items->>'$[0].revision'=? ORDER BY created_at,issue_id LIMIT 1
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
        if(!catalog.owners().contains(input.owner())) throw invalid("请选择有效的项目负责人");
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
                INSERT INTO aqp_issue(issue_id,root_id,origin_trial,owner_name,cause,required_items,original_items)
                VALUES(?,?,?,?,?,?,?)
                """,issue.toString(),root,id.toString(),input.owner().strip(),input.cause().strip(),PlanCodec.encode(required),
                PlanCodec.encode(originals(item,input.related())));
        db.update("INSERT INTO aqp_incident(issue_id,trial_id) VALUES(?,?)",issue.toString(),id.toString());
        log(issue.toString(),"OPEN",input.owner(),title(input.title(),item.spec().question()),
            input.category()==null || input.category().isBlank()?"其他":input.category(),Objects.requireNonNullElse(input.severity(),"P2"),
            input.cause(),null,Member.creator());
        return issue;
    }

    /**
     * 查询首次归因时的原始用例修订。
     *
     * <p>保留归因时的原始修订，供后续区分产品修复和判据纠错。</p>
     *
     * @param origin 引发问题的原始用例
     * @param related 关联的其他用例修订
     * @return 首次归因时的原始用例修订
     */
    private List<CaseItem> originals(CaseItem origin,List<Ref> related) {
        var result=new ArrayList<CaseItem>();
        result.add(origin);
        for (Ref ref:related) result.add(collections.resolve(ref));
        return result;
    }

    /**
     * 为转正的质检样本创建关联问题单。
     *
     * <p>质检转正仍是草稿。立刻创建可追溯的原单，人工批准后才允许正式复验。</p>
     *
     * @param p 从质检来源转正的申请
     * @param item 评测用例及其修订信息
     * @param run 评测批次编号
     */
    @Transactional
    public void promoted(Promotion p,CaseItem item,String run) {
        var trial=lineage.list(run).getFirst().trialId();
        var reason=p.reason().strip();
        String issueId=UUID.randomUUID().toString();
        db.update("""
                INSERT INTO aqp_issue(issue_id,root_id,origin_trial,owner_name,cause,required_items,source_id,original_items)
                VALUES(?,?,?,?,?,?,?,?)
                """,issueId,trial,trial,Member.creator(),reason.substring(0,Math.min(512,reason.length())),
                PlanCodec.encode(List.of(item)),p.sourceId().toString(),PlanCodec.encode(List.of(item)));
        log(issueId,"OPEN",Member.creator(),title(null,item.spec().question()),p.cause(),"P2",reason,null,Member.creator());
    }

    /**
     * 列出按创建时间倒序排列的问题单。
     *
     * <p>按创建时间倒序查询问题，并从实际执行记录推导进度。</p>
     *
     * @return 按创建时间倒序排列的问题单
     */
    @Transactional(readOnly=true)
    public List<Issue> list() {
        return db.queryForList("SELECT issue_id FROM aqp_issue ORDER BY created_at DESC",String.class)
                .stream().map(this::read).toList();
    }

    /**
     * 读取结合验证历史计算出的问题详情。
     *
     * <p>结合最新验证、构建回执、复发事件和审核有效性计算问题当前状态。</p>
     *
     * @param id 问题单编号
     * @return 结合验证历史计算出的问题详情
     */
    private Issue read(String id) {
        // 步骤按登记序号从新到旧排列，整批已完成、至少有一个试次且全部通过，才进入后续回执与审核检查。
        var steps = db.query("""
                SELECT v.id,v.run_id,v.phase,v.fix_ref,r.status,v.actor,v.source_trial,
                    COUNT(t.trial_id) planned,
                    SUM(CASE WHEN t.status='DONE' AND t.result->>'$.verdict'='PASS' THEN 1 ELSE 0 END) passed
                FROM aqp_issue_run v JOIN aqp_run r USING(run_id) JOIN aqp_trial t USING(run_id)
                WHERE v.issue_id=? GROUP BY v.id,v.run_id,v.phase,v.fix_ref,r.status ORDER BY v.id DESC
                """,(r,n)->new Step(r.getLong(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),
                        "DONE".equals(r.getString(5)) && r.getInt(8)>0 && r.getInt(8)==r.getInt(9),r.getString(6),r.getString(7)),id);
        return db.query("SELECT * FROM aqp_issue WHERE issue_id=?", (r,n)->{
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
                    // 先检查操作人和全批回执，再核对当前必测范围和审批。只有全量阶段继续读取发布复核决定。
                    if (last.actor()==null || !verified(detail)) state="缺少构建回执";
                    else if (!actual.containsAll(items) || items.stream().anyMatch(i->!standards.approved(i,false))) state="审核已失效";
                    // 旧版判据的通过记录仍可查阅，但不能用于新版全量。复用原复验入口和修复标识，
                    // 避免列表只允许全量、提交时又因配置变化拒绝。判据换版仍走独立纠错。
                    else if (!sameEvaluationPolicy(detail.run().plan())) state="待复验";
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
            var history=db.queryForList("SELECT * FROM aqp_issue_action WHERE issue_id=? ORDER BY id DESC",id);
            // 最近一次业务推进只影响人工阶段；执行结果和审核失效有更高优先级。
            var step=history.stream().filter(h->!"EDIT".equals(h.get("action"))).findFirst().orElse(Map.of());
            String action=Objects.toString(step.get("action"),"");
            if("CLOSE".equals(action) && !Set.of("RELAPSE","RECHECK").contains(Objects.toString(r.getString("pending"),"")) && !"审核已失效".equals(state))
                state="已关闭";
            else if(!active && Set.of("待修复复测","待继续修复","换版待复验").contains(state)){
                state=switch(action){
                    case "START" -> "修复中";
                    case "READY" -> "待复验";
                    case "OPEN","" -> "待确认";
                    default -> "待修复";
                };
            }
            // 问题全量提交不携带普通复测的 parentId。必须独立核对上一批未结调用，避免重复派发。
            if(!active && !"已关闭".equals(state) && !steps.isEmpty() && awaitingCheck(steps.getFirst().runId()))
                state="调用待核实";
            return new Issue(UUID.fromString(id),r.getString("origin_trial"),r.getString("owner_name"),
                    r.getString("cause"),items,state,steps,events,r.getString("source_id"),original,baseline,history);
        },id).stream().findFirst().orElseThrow(EvaluationException::missing);
    }

    /**
     * 查询问题最近一次验证中的未核实外部请求。核实后重新根据原报告决定可执行操作。
     * @param runId 上次验证的批次编号
     * @return 是否有结果未知且尚未核实的调用
     */
    private boolean awaitingCheck(String runId) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM aqp_trial t JOIN aqp_execution_attempt a USING(trial_id)
                 WHERE t.run_id=? AND a.stage='VERIFY' AND a.checked_by IS NULL)
                """,Boolean.class,runId));
    }

    /**
     * 仅比较控制端身份、评分和指标版本，不在问题列表或项目锁内逐单请求 Agent。
     * 提交时仍须核对真实部署、签名和版本授权。
     * @param plan 上次通过的复验或全量计划
     * @return 计划具有完整快照且仍符合当前控制端的评测配置时为真
     */
    private boolean sameEvaluationPolicy(RunPlan plan) {
        var frozen=plan.environment();
        return frozen!=null && frozen.equals(planner.environment(frozen.agent()));
    }

    /**
     * 全量批次未全部通过时，逐题查找本单必测修订的可信通过记录。每个修订只需有一次匹配计划的 PASS。
     *
     * @param step 需要核对通过情况的验证步骤
     * @param required 当前问题要求通过的用例修订
     * @return 本问题的必测用例是否全部可信通过
     */
    private boolean ownItemsPassed(Step step,List<CaseItem> required) {
        if (!"DONE".equals(step.status()) || step.actor()==null) return false;
        var run=runs.detail(UUID.fromString(step.runId()));
        return !required.isEmpty() && required.stream().allMatch(item->run.trials().stream().anyMatch(t->
                item.equals(t.item()) && t.result()!=null && "PASS".equals(t.result().verdict())
                && run.run().plan().accepts(t.result().trace())));
    }

    /**
     * 读取最近一次关联失败的构建，尚无复发事件时使用建单试次。
     *
     * <p>只有真实回执可以充当产品修复的前后版本证据，文本标识不参与判定。</p>
     *
     * @param origin 建立问题单的原始试次编号
     * @param events 按完成时间倒序排列的关联失败记录
     * @return 所选试次的可信构建标识，缺少可信回执时为空串，不向前寻找其他记录
     */
    private String baseline(String origin,List<Incident> events) {
        // 最新一次失败代表当前修复基线。若该次无法核实，不能用更早的构建代替。
        var id=UUID.fromString(events.isEmpty()?origin:events.getFirst().trialId());
        var row=runs.evidence(id);
        var t=row.result()==null ? null : row.result().trace();
        return t!=null && t.receipt()!=null && t.trusted(t.receipt().build()) ? t.receipt().build() : "";
    }

    /**
     * 在问题关联的事件中查找相同的回执构建号，防止重复使用曾失败的制品。此查询不重新校验回执。
     *
     * @param issue 问题单编号
     * @param build 被测服务的构建标识
     * @return 指定构建是否曾在该问题上失败
     */
    private boolean failedOnBuild(String issue,String build) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM aqp_trial t JOIN aqp_incident i USING(trial_id)
                    WHERE i.issue_id=? AND t.result->>'$.trace.receipt.build'=?)
                """,Boolean.class,issue,build));
    }

    /**
     * 判断整批试次是否均具备匹配的可信回执。
     *
     * @param detail 批次计划及执行明细
     * @return 整批试次是否均具备匹配的可信回执
     */
    private boolean verified(RunDetail detail) {
        var plan=detail.run().plan();
        return !detail.trials().isEmpty() && detail.trials().stream().allMatch(t ->
                t.result()!=null && plan.accepts(t.result().trace()));
    }

    /**
     * 列出仍阻碍发布复核的问题。只有进入复核或观察相关状态、必测修订齐全，且上次验证的构建、端口、环境均与候选相同，才能接续。
     *
     * @param candidate 待复核的候选计划
     * @return 仍阻碍候选批次复核的问题
     */
    public List<String> blockers(RunPlan candidate) {
        List<String> result=new ArrayList<>();
        for (var i:list()) {
            if("已关闭".equals(i.state()))continue;
            if (Set.of("待发布复核","待观察","需核对最新全量").contains(i.state())
                    && candidate.request().items().containsAll(i.items())) {
                var plan=runs.detail(UUID.fromString(i.steps().getFirst().runId())).run().plan();
                if (plan.build().equals(candidate.build()) && plan.agentPort()==candidate.agentPort() && java.util.Objects.equals(plan.environment(),candidate.environment())) continue;
            }
            result.add(i.id()+" · "+i.state());
        }
        return result;
    }

    /**
     * 推进问题复现或修复验证。
     *
     * <p>锁住问题后重读最后一次验证。两个窗口提交相同意图只派发一次，不同意图要求刷新。</p>
     *
     * @param issueId 待推进的问题单编号
     * @param mode 本次问题验证的阶段或操作类型
     * @param action 本次验证的修复说明和预期状态
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @param member 执行操作的认证账号
     * @return 新建或复用的验证批次回执
     * @throws com.ai.aqp.exception.EvaluationException 身份、步骤或审核依据失效，验证版本不符合复验条件，或回归范围缺少保护项时
     */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public RunReceipt advance(UUID issueId,String mode,Action action,UUID key,Member member) {
        String actor=member.name();
        if (planner.aics()) throw conflict("客服首期只支持原批同版本复现，不接受修复验证");
        boolean full="regress".equals(mode), correction="correct".equals(mode);
        if (correction ? !member.reviewer() : !member.editor()) throw invalid("只有审核人可确认判据纠错");
        fleet.prepareManifests();
        project.lock();
        String id = issueId.toString();
        if (db.queryForList("SELECT issue_id FROM aqp_issue WHERE issue_id=? FOR UPDATE",String.class,id).isEmpty()) throw missing();
        Issue issue = read(id);
        String phase=full?"FULL":correction?"RULE":"VERIFY";
        // 按提交键、问题、阶段和去空白的修复说明查找历史批次。全量重试省略版本时沿用已提交版本。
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
        // 先处理相同提交键的重试，再比较最新步骤号。这样重复点击可取回原批次，过期页面却不能发起下一轮。
        Step last = issue.steps().isEmpty() ? null : issue.steps().getFirst();
        if (action.expectedSeq()!=(last==null?0L:last.seq()) || issue.state().equals("执行中"))
            throw conflict("问题已更新或正在执行，请刷新后重试");
        if("已关闭".equals(issue.state()))throw conflict("该问题已关闭，等待新的复发证据");
        if("调用待核实".equals(issue.state()))throw conflict("上一批有未核实的调用，请管理员先在运行监控中核对");
        if(!full && !correction){
            if(!"待复验".equals(issue.state()))throw conflict("请先确认问题并提交修复版本");
            var ready=issue.history().stream().filter(h->"READY".equals(h.get("action"))).findFirst().orElseThrow();
            if(!action.fix().strip().equals(ready.get("fix_version")))throw conflict("复验版本须与已提交的修复版本一致");
        }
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
            // 指定版本时比较部署快照，允许同一构建修复配置。使用默认目标时按构建标识排除已失败的版本。
            if (!correction && version!=null) {
                // 同一制品的配置修复必须有真实变化。改名、换端口及重新冻结不构成修复。
                var chosen=planner.verified(version);
                var originalTrial=runs.evidence(UUID.fromString(issue.origin()));
                var trace=originalTrial.result().trace();
                if(trace==null || trace.receipt()==null || !trace.trusted(trace.receipt().build())
                        || trace.receipt().snapshot()==null)throw conflict("缺少原始失败的真实版本回执");
                var prior=PlanCodec.decode(trace.receipt().snapshot(),com.fasterxml.jackson.databind.JsonNode.class);
                var next=com.ai.aqp.service.FrozenTargets.profile(chosen.manifest());
                // 固定环境、权限和账本，避免验证条件变化掩盖修复效果。允许更换制品或调整有相应判据覆盖的配置。
                if(!Objects.equals(prior.get("environment"),next.get("environment")) ||
                        !Objects.equals(prior.get("permissions"),next.get("permissions")) ||
                        !Objects.equals(prior.get("ledger"),next.get("ledger")))
                    throw conflict("隔离域、权限或账本变化，不能作为同条件修复");
                if(trace.receipt().build().equals(next.path("build").asText()))
                    com.ai.aqp.service.FrozenTargets.profile(trace.receipt().snapshot());
                var coverage=DuelCoverage.inspect(DuelCoverage.differences(trace.receipt().snapshot(),chosen.manifest()),
                        new RunRequest(items,1,null,List.of(),null));
                if(!coverage.sufficient())throw conflict("修复验证缺少必要判据："+String.join("、",coverage.uncovered()));
                // 原始快照按 JSON 内容比较，关联失败则按回执快照原文比较，命中任一项都不能作为新修复。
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
            // 全量回归沿用上一轮通过验证的部署，同时复核当前环境，避免只凭相同修复说明跨版本复用结果。
            RunPlan verified = runs.detail(UUID.fromString(last.runId())).run().plan();
            if(version!=null && !version.equals(verified.request().versionId()))
                throw conflict("沉淀回归必须沿用复验版本");
            version=verified.request().versionId();
            if(!planner.current(verified))throw conflict("被测版本或评测配置已变化，请刷新问题单并按原标准重新复验");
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
            // 将合并后的完整清单发布为新回归快照，与批次提交共用事务。任何一步失败都不保留半成品。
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
                // 步骤表只记录主问题的来源试次，各关联题的来源分别保存在试次关系表中。
                if (n==0) source=prior;
                if (prior!=null) lineage.inherit(slots.get(n).trialId(),prior);
            }
            db.update("UPDATE aqp_issue SET pending=NULL WHERE issue_id=?",id);
        }
        db.update("INSERT INTO aqp_issue_run(run_id,issue_id,phase,fix_ref,actor,source_trial) VALUES(?,?,?,?,?,?)",
                receipt.runId(),id,phase,action.fix().strip(),actor,source);
        if(!full){
            var h=issue.history().isEmpty()?Map.<String,Object>of():issue.history().getFirst();
            log(id,"VERIFY",issue.owner(),Objects.toString(h.get("title"),"历史问题"),Objects.toString(h.get("category"),"其他"),
                    Objects.toString(h.get("severity"),"P2"),"开始复验 "+receipt.runId(),action.fix(),actor);
        }
        return receipt;
    }

    /** 未提供单独标题时沿用来源题面。
     * @param value 人工标题
     * @param question 原始问题
     * @return 限长标题
     */
    private String title(String value,String question){
        return value!=null && !value.isBlank()?value.strip():question.substring(0,Math.min(120,question.length()));
    }

    /** 追加问题单快照。调用方持有单据锁或正在创建新单。
     * @param id 问题编号
     * @param action 动作
     * @param owner 项目负责人
     * @param title 名称
     * @param category 归因
     * @param severity 严重程度
     * @param note 操作说明
     * @param fix 修复版本，可空
     * @param actor 操作人
     */
    private void log(String id,String action,String owner,String title,String category,String severity,String note,String fix,String actor){
        db.update("""
            INSERT INTO aqp_issue_action(issue_id,action,owner_name,title,category,severity,note,fix_version,actor)
            VALUES(?,?,?,?,?,?,?,?,?)
            """,id,action,owner,title,category,severity,note,fix,actor);
    }

    /** 状态机只开放人工步骤。复验、回归与待观察均由运行证据和独立审批决定。
     * @param issueId 问题编号
     * @param f 本次操作
     * @param member 当前项目成员
     * @throws com.ai.aqp.exception.EvaluationException 状态已变化、角色不符或缺少依据
     */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void change(UUID issueId,IssueChange f,Member member){
        project.lock();
        String id=issueId.toString();
        if(db.queryForList("SELECT issue_id FROM aqp_issue WHERE issue_id=? FOR UPDATE",String.class,id).isEmpty())throw missing();
        var issue=read(id);
        long seq=issue.history().isEmpty()?0:((Number)issue.history().getFirst().get("id")).longValue();
        if(f.expected()!=seq || Set.of("执行中","已关闭").contains(issue.state()))throw conflict("问题已更新或不允许变更");
        boolean close="CLOSE".equals(f.action());
        if(close?!member.reviewer():!member.editor())throw invalid("当前角色不能执行此操作");
        if(!catalog.owners().contains(f.owner()))throw invalid("负责人必须是有效项目成员");
        boolean allowed=switch(f.action()){
            case "EDIT" -> true;
            case "CONFIRM" -> "待确认".equals(issue.state());
            case "START" -> "待修复".equals(issue.state());
            case "READY" -> "修复中".equals(issue.state()) && f.fixVersion()!=null && !f.fixVersion().isBlank();
            case "CLOSE" -> "待观察".equals(issue.state()) && issue.owner().equals(f.owner())
                    && !member.name().equals(issue.owner()) && !issue.steps().isEmpty()
                    && "FULL".equals(issue.steps().getFirst().phase()) && issue.steps().getFirst().passed()
                    && project.current(issue.steps().getFirst().runId());
            default -> false;
        };
        if(!allowed)throw conflict("必须按实际进度推进，关闭前需全量回归并独立复核通过");
        if(!close)db.update("UPDATE aqp_issue SET owner_name=? WHERE issue_id=?",f.owner(),id);
        var prior=issue.history().isEmpty()?Map.<String,Object>of():issue.history().getFirst();
        log(id,f.action(),f.owner(),close?Objects.toString(prior.get("title"),"历史问题"):f.title(),
                close?Objects.toString(prior.get("category"),"其他"):f.category(),close?Objects.toString(prior.get("severity"),"P2"):f.severity(),
                f.note(),"READY".equals(f.action())?f.fixVersion().strip():null,member.name());
    }
}
