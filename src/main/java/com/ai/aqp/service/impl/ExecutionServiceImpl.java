package com.ai.aqp.service.impl;

import com.ai.aqp.dto.TrialResult;
import com.ai.aqp.repository.RunRepository;
import com.ai.aqp.repository.TrialRepository;
import com.ai.aqp.service.ExecutionService;
import com.ai.aqp.service.RunPlanner;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 在短事务内领取试次或提交执行结果，同步维护试次与批次状态。
 *
 * <p>领取、取消、正常完成与超时回收统一按批次在前、执行在后的顺序加锁。</p>
 */
@Service
@RequiredArgsConstructor
public class ExecutionServiceImpl implements ExecutionService {

    private final RunRepository runs;
    private final TrialRepository trials;
    private final RunPlanner planner;
    private final com.ai.aqp.repository.ProjectRepository project;

    /**
     * 在事务内先锁可领取的批次，再锁其中位置最靠前的排队试次并启动两者。选版任务的部署核验留到事务外提问前。
     *
     * @return 当前实例可执行的一个任务，无可用任务时为空
     */
    @Override
    @Transactional
    public Optional<Task> claim() {
        return runs.lockNext(planner.target(), planner.judgeVersion(),planner.workerKey()).filter(runs::capacity).flatMap(runId -> trials.lockNext(runId).map(trial -> {
            runs.start(runId);
            trials.start(trial.id());
            return new Task(new ExecutionId(runId, trial.id()), trial.item().spec(),runs.branch(runId));
        }));
    }

    /**
     * 锁定批次并尝试将运行中的试次写为已完成。写入成功后按来源处理失败，无排队或在途试次时关闭批次。
     *
     * @param id 唯一定位本次执行的批次与试次编号
     * @param result 待写回的试次判分结果
     * @param elapsedMs 从提问到判分的耗时（毫秒），失联时为空
     * @return 是否由本次调用完成终态写入
     */
    @Override
    @Transactional
    public boolean finish(ExecutionId id, TrialResult result, Long elapsedMs) {
        // 只有判分失败可能修改项目保护状态，按项目、批次、试次的顺序加锁，避免和项目级操作反向等待。
        boolean protect="FAIL".equals(result.verdict()) && !planner.aics();
        if (protect) project.lock();
        String state = runs.lockStatus(id.runId());
        // 回包和失联回收都只允许更新 RUNNING。输掉竞争的一方不能再登记失败或推进批次。
        if (!trials.complete(id.runId(), id.trialId(), result, elapsedMs)) {
            return false;
        }
        // 原始对比实验跳过项目失败处理，实验复现只补事件，其他正式批次还会标记复发并检查保护范围。
        if (protect) {
            String scope=runs.failureScope(id.runId());
            if(!"EXPERIMENT".equals(scope))project.failure(id.trialId(),"FORMAL".equals(scope));
        }
        runs.closeIfIdle(id.runId(), "CANCELLING".equals(state));
        return true;
    }
}
