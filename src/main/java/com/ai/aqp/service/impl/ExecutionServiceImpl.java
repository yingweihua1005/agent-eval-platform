package com.ai.aqp.service.impl;

import com.ai.aqp.dto.TrialResult;
import com.ai.aqp.repository.RunRepository;
import com.ai.aqp.repository.TrialRepository;
import com.ai.aqp.service.ExecutionService;
import com.ai.aqp.service.RunPlanner;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 领取、取消、正常完成与超时回收统一按批次在前、执行在后的顺序加锁。 */
@Service
@RequiredArgsConstructor
public class ExecutionServiceImpl implements ExecutionService {

    private final RunRepository runs;
    private final TrialRepository trials;
    private final RunPlanner planner;
    private final com.ai.aqp.repository.ProjectRepository project;

    /** 只领取目标与判分版本匹配的任务，在同一事务启动批次和试次。 */
    @Override
    @Transactional
    public Optional<Task> claim() {
        return runs.lockNext(planner.target(), planner.judgeVersion()).flatMap(runId -> trials.lockNext(runId).map(trial -> {
            runs.start(runId);
            trials.start(trial.id());
            return new Task(new ExecutionId(runId, trial.id()), trial.item().spec(),runs.branch(runId));
        }));
    }

    /** 先抢占试次终态，再登记失败并按剩余任务决定批次是否结束。 */
    @Override
    @Transactional
    public boolean finish(ExecutionId id, TrialResult result, Long elapsedMs) {
        if ("FAIL".equals(result.verdict())) project.lock();
        String state = runs.lockStatus(id.runId());
        // 回包和失联回收都只允许更新 RUNNING。输掉竞争的一方不能再登记失败或推进批次。
        if (!trials.complete(id.runId(), id.trialId(), result, elapsedMs)) {
            return false;
        }
        // 首次探索不建单。显式复现只补充事件，正式复验或回归失败才触发保护和复发。
        if ("FAIL".equals(result.verdict())) {
            String scope=runs.failureScope(id.runId());
            if(!"EXPERIMENT".equals(scope))project.failure(id.trialId(),"FORMAL".equals(scope));
        }
        runs.closeIfIdle(id.runId(), "CANCELLING".equals(state));
        return true;
    }

    /** 只枚举超时试次的身份，最终回收仍需通过条件更新。 */
    @Override
    public List<ExecutionId> expired() {
        return trials.expired().stream().map(t -> new ExecutionId(t.getRunId(), t.getTrialId())).toList();
    }
}
