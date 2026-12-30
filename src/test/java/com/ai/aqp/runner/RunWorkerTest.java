package com.ai.aqp.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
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
import com.ai.aqp.runner.ExecutionJournal.Work;
import com.ai.aqp.service.ExecutionService.ExecutionId;
import com.ai.aqp.service.ExecutionService.Task;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 检查正常完成、失联回收与迟到响应能否正确写回和计数。
 *
 * <p>对账、失联、晚到回包都必须遵守同一个写回与计数约定。</p>
 */
class RunWorkerTest {

    private final ExecutionJournal journal = mock(ExecutionJournal.class);
    private final AskSseClient agent = mock(AskSseClient.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final TrialExecutor worker = new TrialExecutor(journal,
            new com.ai.aqp.grader.GradingService(new AnswerTextGrader(),mock(com.ai.aqp.grader.ModelJudge.class),agent),
            new EvaluationMetrics(registry),null,null);
    private final ExecutionId id = new ExecutionId("run", "trial");
    private final Task task = new Task(id, new CaseSpec("问题", List.of("答案"), List.of()));

    /** 会话归属未核实时，即使回答满足规则也不能通过。 */
    @Test void unverifiedAnswerCannotPass(){
        var w=new Work("lease",task,"RUN","ANSWERED",new AgentReply("答案",null,null,false));
        worker.execute(w);
        var result=ArgumentCaptor.forClass(TrialResult.class);
        verify(journal).scored(eq(w),result.capture(),eq("EVIDENCE"));
        assertThat(result.getValue().verdict()).isEqualTo("UNKNOWN");
        assertThat(result.getValue().answer()).isEqualTo("答案");
        verifyNoInteractions(agent);
    }

    /** 失联的问答必须先核实，不允许重新派发。 */
    @Test void expiredExecutionIsNeverSentAgain(){
        var w=new Work("lease",task,"RUN","AGENT",null);
        worker.execute(w);
        verify(journal).scored(eq(w),any(),eq("AGENT_UNKNOWN"));
        verifyNoInteractions(agent);
    }

    /** 裁判失联要保留原答，并拒绝迟到执行器的再次发布。 */
    @Test void lateReplyDoesNotDoubleCount(){
        var w=new Work("old",task,"RUN","JUDGING",new AgentReply("答案",null,null,true));
        worker.execute(w);
        var result=ArgumentCaptor.forClass(TrialResult.class);
        verify(journal).scored(eq(w),result.capture(),eq("JUDGE_UNKNOWN"));
        assertThat(result.getValue().answer()).isEqualTo("答案");
        verify(journal,never()).publish(any());
        assertThat(registry.getMeters()).isEmpty();
    }

    /** 结果已持久化时，恢复只发布报告，不接触外部模型。 */
    @Test void publishOnly(){
        var w=new Work("lease",task,"RUN","SCORED",null);
        when(journal.publish(w)).thenReturn(Optional.of(java.util.Map.entry(TrialResult.error("执行异常",null),10L)));
        worker.execute(w);
        verifyNoInteractions(agent);
        assertThat(registry.get("aqp.trials.completed").tag("verdict","ERROR").counter().count()).isOne();
    }
}
