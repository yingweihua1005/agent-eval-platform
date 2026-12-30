package com.ai.aqp.service;

import com.ai.aqp.dto.CaseSpec;
import com.ai.aqp.dto.TrialResult;
import java.util.Optional;

/**
 * 定义评测试次的领取、结果提交操作，供执行器调度。
 *
 * <p>领取和写回各自使用短事务，调度器不持有数据库行锁。</p>
 */
public interface ExecutionService {

    /**
     * 定位一次待完成或待回收的试次。
     *
     * @param runId 所属评测批次编号
     * @param trialId 批次内的试次编号
     */
    record ExecutionId(String runId, String trialId) {
    }

    /**
     * 执行器成功领取的一次评测任务。
     *
     * @param id 批次和试次标识
     * @param spec 已冻结的问题与判分规则
     * @param branch 本次任务的冻结目标，历史测试构造可为空
     */
    record Task(ExecutionId id, CaseSpec spec,Branch branch) {
        /**
         * 为默认评测目标构造无需指定版本的试次任务。
         *
         * @param id 批次和试次标识
         * @param spec 已冻结的问题与判分规则
         */
        public Task(ExecutionId id,CaseSpec spec){this(id,spec,null);}
    }

    /**
     * 冻结的部署目标及校验条件。
     *
     * <p>指定版本的单批评测和双版本对比都使用该配置，未选版的任务使用默认目标。</p>
     *
     * @param port 目标服务端口
     * @param build 期望的构建摘要
     * @param environment 预检时冻结的运行环境
     */
    record Branch(int port,String build,com.ai.aqp.dto.RunPlan.Environment environment) {
    }

    /**
     * 从队列中领取一条与当前执行器匹配的试次。
     *
     * <p>领取时将批次和试次置为执行中，提交事务后由执行器发起问答。</p>
     *
     * @return 已领取的任务，暂无可运行试次时为空
     */
    Optional<Task> claim();

    /**
     * 提交试次结果并推进所属批次状态。
     *
     * <p>正常回包和超时回收可能同时到达。只有首次结束该试次的调用可以继续推进批次。</p>
     *
     * @param id 唯一定位本次执行的批次与试次编号
     * @param result 待写回的试次判分结果
     * @param elapsedMs 从提问到判分的耗时（毫秒），失联时为空
     * @return 是否由本次调用完成终态写入
     */
    boolean finish(ExecutionId id, TrialResult result, Long elapsedMs);
}
