package com.ai.aqp.service;

import com.ai.aqp.dto.CaseSpec;
import com.ai.aqp.dto.TrialResult;
import java.util.List;
import java.util.Optional;

/** 领取和写回各自使用短事务，调度器不持有数据库行锁。 */
public interface ExecutionService {

    /** 唯一定位一次执行，失联回收无需重新读取规则。 */
    record ExecutionId(String runId, String trialId) {
    }

    /** 仅在领取成功后返回已冻结的输入。 */
    record Task(ExecutionId id, CaseSpec spec,Branch branch) {
        /** 普通任务仍使用默认靶场。 */
        public Task(ExecutionId id,CaseSpec spec){this(id,spec,null);}
    }

    /** 仅双版本试次携带自己的端口、制品和已冻结的运行条件。 */
    record Branch(int port,String build,com.ai.aqp.dto.RunPlan.Environment environment) {
    }

    /** 每轮最多领取一条当前实例可处理的记录。 */
    Optional<Task> claim();

    /** 条件写回，返回是否取得最终写入权。 */
    boolean finish(ExecutionId id, TrialResult result, Long elapsedMs);

    /** 查找可能失联的执行，交给同一个写回方法仲裁。 */
    List<ExecutionId> expired();
}
