package com.ai.aqp.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ai.aqp.client.AgentReply;
import com.ai.aqp.client.AskSseClient;
import com.ai.aqp.dto.CaseSpec;
import com.ai.aqp.dto.TrialResult;
import com.ai.aqp.grader.AnswerTextGrader;
import com.ai.aqp.observability.EvaluationMetrics;
import com.ai.aqp.service.ExecutionService;
import com.ai.aqp.service.ExecutionService.ExecutionId;
import com.ai.aqp.service.ExecutionService.Task;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 对账、失联、晚到回包都必须遵守同一个写回与计数约定。 */
class RunWorkerTest {

    private final ExecutionService executions = mock(ExecutionService.class);
    private final AskSseClient agent = mock(AskSseClient.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final RunWorker worker = new RunWorker(executions, agent, new AnswerTextGrader(),
            new EvaluationMetrics(registry), mock(com.ai.aqp.grader.ModelJudge.class));
    private final ExecutionId id = new ExecutionId("run", "trial");
    private final Task task = new Task(id, new CaseSpec("问题", List.of("答案"), List.of()));

    /** 会话归属未核实时，即使回答满足规则也不能通过。 */
    @Test
    void unverifiedAnswerCannotPass() {
        when(executions.claim()).thenReturn(Optional.of(task));
        when(agent.ask("trial", "问题")).thenReturn(new AgentReply("答案", null, null, false));
        worker.next();
        var result = ArgumentCaptor.forClass(TrialResult.class);
        verify(executions).finish(eq(id), result.capture(), anyLong());
        assertThat(result.getValue().verdict()).isEqualTo("UNKNOWN");
        assertThat(result.getValue().answer()).isEqualTo("答案");
        assertThat(result.getValue().checks()).isEmpty();
    }

    /** 失联回收只能记录执行错误，不能自动重新提问。 */
    @Test
    void expiredExecutionIsNeverSentAgain() {
        when(executions.expired()).thenReturn(List.of(id));
        when(executions.finish(eq(id), any(), isNull())).thenReturn(true, false);
        worker.reconcile();
        worker.reconcile();
        verifyNoInteractions(agent);
        assertThat(registry.get("aqp.trials.completed").tag("verdict", "ERROR").counter().count()).isOne();
        assertThat(registry.find("aqp.trials.duration").timer()).isNull();
    }

    /** 超时回收后的迟到响应不能重复登记指标。 */
    @Test
    void lateReplyDoesNotDoubleCount() {
        when(executions.claim()).thenReturn(Optional.of(task));
        when(agent.ask("trial", "问题")).thenReturn(new AgentReply("答案", null, null, true));
        when(executions.finish(eq(id), any(), anyLong())).thenReturn(false);
        worker.next();
        verify(executions).finish(eq(id), any(), anyLong());
        assertThat(registry.getMeters()).isEmpty();
    }
}
