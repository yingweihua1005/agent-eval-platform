package com.ai.aqp.service.impl;

import static com.ai.aqp.exception.EvaluationException.conflict;

import com.ai.aqp.dto.RunDetail;
import com.ai.aqp.dto.CaseItem;
import com.ai.aqp.dto.RunPreview;
import com.ai.aqp.dto.RunReceipt;
import com.ai.aqp.dto.RunRequest;
import com.ai.aqp.dto.RunSubmission;
import com.ai.aqp.dto.RunSummary;
import com.ai.aqp.dto.RunTarget;
import com.ai.aqp.dto.TrialDetail;
import com.ai.aqp.exception.EvaluationException;
import com.ai.aqp.repository.QualityRepository;
import com.ai.aqp.repository.RunRepository;
import com.ai.aqp.repository.TrialRepository;
import com.ai.aqp.service.RunPlanner;
import com.ai.aqp.service.RunService;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 将预检通过的请求保存为批次和试次队列，提供进度查询、取证与取消。
 *
 * <p>管理批次的创建、查询和取消。提交时重新校验目标环境，真实问答在队列事务外执行。</p>
 */
@Service
@RequiredArgsConstructor
public class RunServiceImpl implements RunService {

    private final RunPlanner planner;
    private final com.ai.aqp.repository.AicsBindingRepository bindings;

    /**
     * 展示阻塞原因、连续等待上限和交付观测。
     * @param id 批次编号
     * @return 控制库实时状态
     */
    @Override
    public java.util.Map<String,Object> queue(UUID id) {
        var rows=db.queryForList("""
            SELECT eval_block_reason AS reason,
                   CASE WHEN eval_block_reason='DAILY_BUDGET' THEN TIMESTAMPDIFF(SECOND,NOW(),CURRENT_DATE+INTERVAL 1 DAY)
                        WHEN eval_block_reason IN ('VERSION_DRIFT','WAITING_TARGET')
                        THEN GREATEST(0,1800-TIMESTAMPDIFF(SECOND,eval_blocked_at,NOW(3))) END AS remaining,
                   (SELECT COUNT(*) FROM aqp_agent_binding b WHERE b.run_id=r.run_id AND delivery_state='MISSING') AS missing,
                   (SELECT COUNT(*) FROM aqp_agent_binding b WHERE b.run_id=r.run_id AND delivery_state='RECEIVED') AS delivered
            FROM aqp_run r WHERE run_id=? AND plan->>'$.environment.policy'='aics-criteria-v1/aics-metrics-v1'
            """,id.toString());
        // 普通计划没有交付回执，未知批次仍返回 404。
        if (!rows.isEmpty()) return rows.getFirst();
        runs.find(id).orElseThrow(EvaluationException::missing);
        return java.util.Map.of();
    }
    private final com.ai.aqp.codec.AicsArchive archive;
    private final org.springframework.jdbc.core.JdbcTemplate db;

    /**
     * 核实任务规模及复测来源，未核账的操作不得改用重跑绕开。
     * @param total 本次评测展开的试次数，配对包含两侧
     * @param parent 普通批次或实验父编号，首次提交为空
     * @throws com.ai.aqp.exception.EvaluationException 超出任务上限或原批次仍有待核实调用
     */
    void checkLimits(int total,UUID parent){
        int limit=db.queryForObject("SELECT batch_limit FROM aqp_project",Integer.class);
        if(total>limit)throw conflict("超出项目单任务上限 "+limit+" 次，请拆分或联系管理员");
        if(parent!=null && db.queryForObject("""
            SELECT COUNT(*) FROM aqp_execution_attempt a JOIN aqp_trial t USING(trial_id)
            WHERE a.stage='VERIFY' AND a.checked_by IS NULL AND
                (t.run_id=? OR EXISTS(SELECT 1 FROM aqp_duel d WHERE d.duel_id=? AND t.run_id IN(d.base_run,d.next_run)))
            """,Integer.class,parent.toString(),parent.toString())>0)
            throw conflict("原批次有未核实的调用，请管理员先在运行保障核账");
    }
    private final com.ai.aqp.repository.ProjectRepository project;
    private final com.ai.aqp.repository.StandardRepository standards;
    private final com.ai.aqp.repository.LineageRepository lineage;

    /**
     * 核验提交范围与审批状态。
     *
     * <p>预检与提交都检查。评测集允许无标注探索，金标/回归全量必须逐项有效。</p>
     *
     * @param request 批次用例、重复次数和来源信息
     * @param lock 是否锁定读取的记录
     * @throws com.ai.aqp.exception.EvaluationException 全集范围与来源混用、题库清单已变化或选中的修订未满足审批或时效要求时
     */
    void validateScope(RunRequest request, boolean lock) {
        if (lock) project.lock();
        if (request.parentId()!=null && planner.aics()) bindings.requireLiveSources(request);
        checkLimits(request.items().size()*request.repeats(),request.parentId());
        String kind = standards.kind(request.snapshotId());
        if (request.selection()!=null && java.util.Set.of("BASE_CASE","BAD_CASE","FULL_REGRESSION").contains(request.selection())) {
            // 只有全量允许携带正式回归快照。即使当前只有一类题，分类回归也不能成为发布候选。
            boolean full="FULL_REGRESSION".equals(request.selection());
            if (request.parentId()!=null || request.sourceVersion()!=null || !request.sourceTrials().isEmpty()
                    || (full ? !"REGRESSION".equals(kind) : request.snapshotId()!=null))
                throw conflict("回归范围与题集来源不一致，请返回回归测试重新选择");
            var required=project.regressionItems(request.selection());
            // 题集排序可以不同，但数量、修订和判据都要一致。提交时在项目锁内重查，防止确认期间发生换版。
            if (required.isEmpty() || required.size()!=request.items().size()
                    || !new java.util.HashSet<>(request.items()).containsAll(required))
                throw conflict("回归范围已变化，请刷新页面后核对题目和修订");
            if (!full) standards.check(request.items(),lock);
        } else if (request.selection()!=null) {
            if (request.snapshotId()!=null || request.parentId()!=null || request.sourceVersion()!=null)
                throw conflict("全集范围不能混用快照或复测来源");
            var latest=new java.util.LinkedHashMap<UUID,CaseItem>();
            var excluded=new java.util.HashSet<CaseItem>();
            for (var c:standards.list()) {
                var i=c.item();
                if (java.util.Set.of("EXPIRED","DISABLED").contains(c.state())) excluded.add(i);
                if ("APPROVED".equals(request.selection()) && !"APPROVED".equals(c.state())) continue;
                // 全部题目取各题最新修订。只选已批准题目时先筛状态，再取该题最新获批修订，避免草稿挤掉已发布版本。
                latest.merge(i.caseId(),i,(a,b)->a.revision()>b.revision()?a:b);
            }
            // 全库先选最新版再排除停用和失效项，避免回退到旧标准。
            latest.values().removeAll(excluded);
            // 全集模式同时核对数量和内容，防止预检后题库增删或换版，页面仍按旧清单提交。
            if (latest.size()!=request.items().size() || !new java.util.HashSet<>(request.items()).containsAll(latest.values()))
                throw conflict("题库范围已变动，请刷新后核对清单");
        }
        // 金标集和回归测试集按快照要求每项已获批。所有范围都要排除已失效修订，包括探索和选测。
        if ("GOLD".equals(kind) || "REGRESSION".equals(kind)) standards.check(request.items(),lock);
        if (request.items().stream().anyMatch(i->i.caseId()!=null && standards.expired(i,lock)))
            throw conflict("存在已失效的修订，请重新送审并更换版本");
    }
    private final RunRepository runs;
    private final TrialRepository trials;
    private final QualityRepository quality;

    /**
     * 查询默认评测目标与判分版本。
     *
     * @return 默认评测目标与判分版本
     */
    @Override
    public RunTarget target() {
        return planner.target();
    }

    /**
     * 在可重复读事务内校验选择范围和审批，再由计划器复核题目、复测来源及部署，生成提交摘要。
     *
     * @param request 批次用例、重复次数和来源信息
     * @return 展开后的执行规模、计划和确认摘要
     */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public RunPreview preview(RunRequest request) {
        validateScope(request,false);
        return planner.preview(request, this::readDetail);
    }

    /**
     * 确认计划并提交评测任务。
     *
     * <p>读已提交让竞争失败的一方能够看到另一实例刚提交的相同请求。</p>
     *
     * @param submission 批次请求及预检摘要
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @return 新建或复用的批次编号回执
     * @throws com.ai.aqp.exception.EvaluationException 提交时重新计算的计划摘要与预检不符，或同一提交编号已绑定其他计划时
     */
    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RunReceipt submit(RunSubmission submission, UUID key) {
        var existing=runs.findSubmitted(key,submission.planDigest());
        if(existing.isPresent()){
            var saved=runs.find(UUID.fromString(existing.get())).orElseThrow();
            if(!saved.plan().request().equals(submission.request()))throw conflict("提交编号已用于其他请求");
            return new RunReceipt(existing.get());
        }
        // 预检可能调用目标签名接口。先完成外部读取，锁内只复查题库和审核范围。
        var preview = planner.preview(submission.request(), this::readDetail);
        validateScope(submission.request(),true);
        if (!preview.planDigest().equals(submission.planDigest())) {
            throw conflict("计划已改变，请重新预检");
        }
        String id = UUID.randomUUID().toString();
        try {
            runs.insert(id, key, preview);
        } catch (DuplicateKeyException e) {
            // 写入发生唯一键冲突后，只有提交键和计划摘要同时匹配才能返回原批次。直接返回也避免再次入队。
            return runs.findSubmitted(key, preview.planDigest()).map(RunReceipt::new)
                    .orElseThrow(() -> conflict("同一提交编号对应的计划不一致"));
        }
        // 明细插入失败必须连带回滚批次，不能留下半个队列。
        trials.enqueue(id, submission.request());
        lineage.bind(id,submission.request());
        var request=submission.request();
        // 失败子集复测不能替代全量回归，即使部分题目刚好覆盖当前保护范围。
        if (preview.plan().canNominate() && "REGRESSION".equals(standards.kind(request.snapshotId())) && request.sourceTrials().isEmpty())
            project.nominate(id,request.items());
        UUID parent = submission.request().parentId();
        if (parent != null) quality.inheritVerification(parent.toString(),id);
        return new RunReceipt(id);
    }

    /**
     * 列出最近提交的批次摘要。
     *
     * @return 最近提交的批次摘要
     */
    @Override
    public List<RunSummary> recent() {
        return runs.recent();
    }

    /**
     * 查询批次计划与有序试次明细。
     *
     * <p>在同一数据库快照读取批次和试次，避免统计与列表错位。</p>
     *
     * @param id 评测批次编号
     * @return 批次计划与有序试次明细
     */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public RunDetail detail(UUID id) {
        return readDetail(id);
    }

    /**
     * 在调用方事务内先查批次，再按执行顺序读取试次。批次不存在时抛出资源不存在异常，复测资格由计划器另行判断。
     *
     * @param id 评测批次编号
     * @return 批次与试次详情
     */
    private RunDetail readDetail(UUID id) {
        return new RunDetail(runs.find(id).orElseThrow(EvaluationException::missing), trials.list(id.toString()));
    }

    /**
     * 读取指定试次的回答与判分证据。
     *
     * @param id 评测试次编号
     * @return 指定试次的回答与判分证据
     */
    @Override
    public TrialDetail evidence(UUID id) {
        var detail=trials.find(id).orElseThrow(EvaluationException::missing);
        var result=detail.result();
        if (result==null || result.trace()==null || !"AICS".equals(result.trace().source())) return detail;
        // 明细按次复核部署、授权和原件。离线时仍可查非敏感统计。
        var rows=db.queryForList("""
            SELECT t.run_id,a.reply FROM aqp_execution_attempt a JOIN aqp_trial t USING(trial_id)
            WHERE a.kind='RUN' AND a.trial_id=? AND a.reply IS NOT NULL AND a.proof_until>UTC_TIMESTAMP(3)
            """,id.toString());
        if (rows.size()!=1 || !planner.aics()) return detail;
        String run=rows.getFirst().get("run_id").toString();
        var branch=runs.branch(run);
        var client=planner.customer();
        if (!client.authorized(branch.environment())) return detail;
        var reply=archive.open(id.toString(),rows.getFirst().get("reply").toString());
        client.facts(new com.ai.aqp.service.ExecutionService.Task(
                new com.ai.aqp.service.ExecutionService.ExecutionId(run,id.toString()),detail.item().spec(),branch),reply);
        if (!com.ai.aqp.grader.AicsGrader.safe(reply.answer())) return detail;
        var visible=new com.ai.aqp.dto.TrialResult(result.verdict(),result.reason(),reply.answer(),
                result.trace(),result.checks(),result.review(),result.assessment());
        return new TrialDetail(detail.id(),detail.position(),detail.item(),detail.status(),detail.elapsedMs(),visible);
    }

    /**
     * 在一个事务内取消普通批次或配对实验的两侧，保留在途试次，接口不等待远程请求结束。
     *
     * @param id 评测批次编号
     */
    @Override
    @Transactional
    public void cancel(UUID id) {
        // 历史可读不等于当前执行器可以操作旧部署的队列。
        var plan=runs.find(id).orElseThrow(EvaluationException::missing).plan();
        if (!planner.handles(plan)) throw conflict("请在获授权的原执行目标取消该批次");
        for(String runId:runs.cancellationScope(id.toString())) cancelOne(runId);
    }

    /**
     * 处理单个批次的取消与收尾。
     *
     * @param runId 评测批次编号
     */
    private void cancelOne(String runId) {
        if (!runs.beginCancel(runId)) {
            // 已取消、取消中或已结束的批次可重复请求，只有批次不存在才报错。
            runs.find(UUID.fromString(runId)).orElseThrow(EvaluationException::missing);
            return;
        }
        trials.cancelQueued(runId);
        // 没有在途任务时立即转为 CANCELLED，否则保留 CANCELLING，等最后一个试次写回再关闭。
        runs.closeIfIdle(runId, true);
    }
}
