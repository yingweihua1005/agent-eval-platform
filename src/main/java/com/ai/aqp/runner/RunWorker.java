package com.ai.aqp.runner;

import com.ai.aqp.client.AgentReply;
import com.ai.aqp.client.AskSseClient;
import com.ai.aqp.dto.TrialResult;
import com.ai.aqp.grader.AnswerTextGrader;
import com.ai.aqp.observability.EvaluationMetrics;
import com.ai.aqp.service.ExecutionService;
import com.ai.aqp.service.ExecutionService.ExecutionId;
import com.ai.aqp.service.ExecutionService.Task;
import java.util.List;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 每实例串行消费。跨 Bean 调用事务服务，确保发 HTTP 请求时已经释放行锁。 */
@Component
@RequiredArgsConstructor
public class RunWorker {

    private final ExecutionService executions;
    private final AskSseClient agent;
    private final AnswerTextGrader grader;
    private final EvaluationMetrics metrics;
    private final com.ai.aqp.grader.ModelJudge judge;

    @org.springframework.beans.factory.annotation.Autowired
    private com.ai.aqp.client.TargetFleet fleet;
    @org.springframework.beans.factory.annotation.Autowired
    private com.ai.aqp.service.RunPlanner planner;

    /** 每轮结束后间隔 300 毫秒领取下一条。 */
    @Scheduled(fixedDelay = 300)
    public void next() {
        executions.claim().ifPresent(this::execute);
    }

    /** 单次耗时包含提问、会话对账和判分，区别于 Agent 自报的生成耗时。 */
    private void execute(Task task) {
        long start = System.nanoTime();
        TrialResult result;
        if(task.branch()==null) {
            result=evaluate(task,agent.ask(task.id().trialId(), task.spec().question()));
        } else {
            result=evaluateBranch(task);
        }
        finish(task.id(), result, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
    }

    /** 真实发送前校验目标，返回后再次核对本次执行的签名，防止预检后换包或串线。 */
    private TrialResult evaluateBranch(Task task) {
        var branch=task.branch();
        try {
            if(!planner.environment(fleet.verified(branch.port())).equals(branch.environment()))
                return TrialResult.error("冻结环境已变化，请重新冻结并预检",null);
            var reply=fleet.client(branch.port()).ask(task.id().trialId(),task.spec().question());
            var trace=reply.trace();
            if(reply.error()!=null)return TrialResult.error(reply.error(),trace);
            if(!reply.verified() || trace==null || !trace.trusted(branch.build())
                    || !branch.environment().agent().equals(trace.receipt().snapshot()))
                return new TrialResult("UNKNOWN","目标执行与冻结证据不一致",reply.answer(),trace,List.of());
            return evaluate(task,reply);
        } catch(com.ai.aqp.exception.EvaluationException e) {
            return TrialResult.error(e.getMessage(),null);
        }
    }

    /** 传输异常、归属未确认和可判分分别处理，避免把缺失证据当成失败或通过。 */
    private TrialResult evaluate(Task task, AgentReply reply) {
        if (reply.error() != null) {
            return TrialResult.error(reply.error(), reply.trace());
        }
        if (!reply.verified()) {
            return new TrialResult("UNKNOWN", "会话记录缺失或不一致，不能确认回答归属",
                    reply.answer(), reply.trace(), List.of());
        }
        return score(task.spec(),reply,task.id().trialId());
    }

    /** 重判和首次判分共用硬约束优先规则。这里只消费已核验的回答，不访问 Agent。 */
    public TrialResult score(com.ai.aqp.dto.CaseSpec spec,AgentReply reply) {
        return score(spec,reply,null);
    }

    /** 试次标识用于校验脱敏槽位；重判沿用原标识，不能创建新的业务任务。 */
    public TrialResult score(com.ai.aqp.dto.CaseSpec spec,AgentReply reply,String trial) {
        var result = grader.grade(spec, reply.answer(), reply.trace());
        String text="UNKNOWN".equals(result.verdict())?"NA":result.verdict();
        TrialResult answer=result;
        var gold = spec.gold();
        // 仅有金标时才调用模型裁判。evidence 用于核对知识，工具摘要单独说明调用状态。
        if (gold != null) {
            var review = judge.judge(spec.question(), reply.answer(), reply.evidence(), gold,
                    reply.trace()!=null && reply.trace().receipt()!=null ? reply.trace().receipt().tools() : "");
            // 明确违反文本规则时不允许由模型高分抵消，裁判故障单独显示。
            boolean broken = "FAIL".equals(result.verdict());
            String verdict = broken ? "FAIL" : review.verdict();
            answer=new TrialResult(verdict, (broken ? "文本断言失败 · " : "") + review.rationale(),
                    reply.answer(), reply.trace(), result.checks(), review);
        }
        return new com.ai.aqp.grader.EvidenceGrader().combine(spec,answer,text,trial,agent);
    }

    /** 失联只标为错误，后续由使用者核实是否需要复测。 */
    @Scheduled(fixedDelay = 10000)
    public void reconcile() {
        for (ExecutionId id : executions.expired()) {
            finish(id, TrialResult.error("执行失联，需先核对靶场记录", null), null);
        }
    }

    /** 仅当本次写入赢得终态更新时计数，防止超时回收和正常完成重复上报。 */
    private void finish(ExecutionId id, TrialResult result, Long elapsedMs) {
        if (executions.finish(id, result, elapsedMs)) {
            metrics.completed(result.verdict(), elapsedMs);
        }
    }
}
