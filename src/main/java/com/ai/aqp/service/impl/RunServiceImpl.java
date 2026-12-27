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

/** 管理批次的创建、查询和取消。提交时重新校验目标环境，真实问答在队列事务外执行。 */
@Service
@RequiredArgsConstructor
public class RunServiceImpl implements RunService {

    private final RunPlanner planner;
    private final com.ai.aqp.repository.ProjectRepository project;
    private final com.ai.aqp.repository.StandardRepository standards;
    private final com.ai.aqp.repository.LineageRepository lineage;

    /** 预检与提交都检查。评测集允许无标注探索，金标/回归全量必须逐项有效。 */
    void validateScope(RunRequest request, boolean lock) {
        if (lock) project.lock();
        String kind = standards.kind(request.snapshotId());
        if (request.selection()!=null) {
            if (request.snapshotId()!=null || request.parentId()!=null || request.sourceVersion()!=null)
                throw conflict("全集范围不能混用快照或复测来源");
            var latest=new java.util.LinkedHashMap<UUID,CaseItem>();
            for (var c:standards.list()) {
                var i=c.item();
                if ("APPROVED".equals(request.selection()) && !"APPROVED".equals(c.state())) continue;
                latest.merge(i.caseId(),i,(a,b)->a.revision()>b.revision()?a:b);
            }
            if (latest.size()!=request.items().size() || !new java.util.HashSet<>(request.items()).containsAll(latest.values()))
                throw conflict("题库范围已变动，请刷新后核对清单");
        }
        if ("GOLD".equals(kind) || "REGRESSION".equals(kind)) standards.check(request.items(),lock);
        if (request.items().stream().anyMatch(i->i.caseId()!=null && standards.expired(i,lock)))
            throw conflict("存在已失效的修订，请重新送审并更换版本");
    }
    private final RunRepository runs;
    private final TrialRepository trials;
    private final QualityRepository quality;

    /** 返回预检与任务领取共用的执行目标。 */
    @Override
    public RunTarget target() {
        return planner.target();
    }

    /** 在同一读取快照下核对范围和父批次，返回待确认的计划摘要。 */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public RunPreview preview(RunRequest request) {
        validateScope(request,false);
        return planner.preview(request, this::readDetail);
    }

    /** 读已提交让竞争失败的一方能够看到另一实例刚提交的相同请求。 */
    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RunReceipt submit(RunSubmission submission, UUID key) {
        validateScope(submission.request(),true);
        // 在项目锁内重新预检，避免用户确认后发生撤审、修订替换或执行目标变化。
        var preview = planner.preview(submission.request(), this::readDetail);
        if (!preview.planDigest().equals(submission.planDigest())) {
            throw conflict("计划已改变，请重新预检");
        }
        String id = UUID.randomUUID().toString();
        try {
            runs.insert(id, key, preview);
        } catch (DuplicateKeyException e) {
            return runs.findSubmitted(key, preview.planDigest()).map(RunReceipt::new)
                    .orElseThrow(() -> conflict("同一提交编号对应的计划不一致"));
        }
        // 明细插入失败必须连带回滚批次，不能留下半个队列。
        trials.enqueue(id, submission.request());
        lineage.bind(id,submission.request());
        var request=submission.request();
        // 失败子集复测不能替代全量回归，即使部分题目刚好覆盖当前保护范围。
        if ("REGRESSION".equals(standards.kind(request.snapshotId())) && request.sourceTrials().isEmpty())
            project.nominate(id,request.items());
        UUID parent = submission.request().parentId();
        if (parent != null) quality.inheritVerification(parent.toString(),id);
        return new RunReceipt(id);
    }

    /** 查询近期批次及其状态汇总。 */
    @Override
    public List<RunSummary> recent() {
        return runs.recent();
    }

    /** 在同一数据库快照读取批次和试次，避免统计与列表错位。 */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public RunDetail detail(UUID id) {
        return readDetail(id);
    }

    /** 使用调用方已有事务，预检只允许引用已完成且不再变化的父批次。 */
    private RunDetail readDetail(UUID id) {
        return new RunDetail(runs.find(id).orElseThrow(EvaluationException::missing), trials.list(id.toString()));
    }

    /** 读取完整试次详情，包含原题、执行结果和诊断引用，区别于单独的知识文本。 */
    @Override
    public TrialDetail evidence(UUID id) {
        return trials.find(id).orElseThrow(EvaluationException::missing);
    }

    /** 停止领取新任务并取消排队试次，已运行的试次结束后再关闭批次。 */
    @Override
    @Transactional
    public void cancel(UUID id) {
        for(String runId:runs.cancellationScope(id.toString())) cancelOne(runId);
    }

    /** 由外层事务统一取消同一对照的两侧，已派发试次仍按原样入账。 */
    private void cancelOne(String runId) {
        if (!runs.beginCancel(runId)) {
            runs.find(UUID.fromString(runId)).orElseThrow(EvaluationException::missing);
            return;
        }
        trials.cancelQueued(runId);
        runs.closeIfIdle(runId, true);
    }
}
