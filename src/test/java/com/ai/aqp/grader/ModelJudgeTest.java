package com.ai.aqp.grader;

import com.ai.aqp.config.JudgeProperties;
import com.ai.aqp.dto.GoldStandard;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 检查裁判评分协议、知识依据核验与异常响应处理。 */
class ModelJudgeTest {
    /** 正文迟迟不结束时应退出等待并取消请求，迟到完成不能改写本次结论。 */
    @Test void incompleteBodyCannotOutliveBudget() {
        var response=new CompletableFuture<HttpResponse<String>>();
        assertThrows(HttpTimeoutException.class,()->ModelJudge.awaitResponse(response,Duration.ofMillis(10)));
        assertTrue(response.isCancelled());
        assertFalse(response.complete(null));
    }

    /** 传输层先超时时仍须识别为超时待核实，保留异常类别。 */
    @Test void headerDeadlineIsStillATimeout() {
        var response=CompletableFuture.<HttpResponse<String>>failedFuture(new HttpTimeoutException("timeout"));
        assertThrows(HttpTimeoutException.class,()->ModelJudge.awaitResponse(response,Duration.ofSeconds(1)));
    }

    private final ModelJudge judge = new ModelJudge(new JudgeProperties("", "", "test"),org.mockito.Mockito.mock(JudgePolicies.class));
    private final GoldStandard gold = new GoldStandard("售后",List.of("说明保修期"),List.of("虚构"),true);

    /**
     * 构造字段齐全且各维度均通过的裁判结果，便于单独改变一项条件。
     *
     * @return 供测试调整单项结论的裁判响应节点
     */
    private ObjectNode scores() {
        var n = new ObjectMapper().createObjectNode().put("relevance",5).put("grounded",5)
                .put("overall",5).put("compliant",5).put("categoryOk",true)
                .put("faith","SUPPORTED").put("cause","NONE").put("rationale","符合材料");
        n.putArray("required").add(true);
        n.putArray("prohibited").add(true);
        return n;
    }

    /** 空证据必须覆盖模型自报的支持结论，强制有据时判未知，明确矛盾时判失败。 */
    @Test void evidenceCannotBeInvented() {
        var review = judge.parse(scores(),gold,"");
        assertEquals("NO_EVIDENCE",review.faith());
        assertEquals("UNKNOWN",review.verdict());
        assertEquals("PASS",judge.parse(scores(),gold,"保修一年").verdict());
        assertEquals("FAIL",judge.parse(scores().put("faith","CONTRADICTED"),gold,"保修一年").verdict());
    }

    /** 越界分数、类型错误和缺项均拒绝解析，合法的未达标项判失败。 */
    @Test void missingOrInvalidMarksCannotPass() {
        assertThrows(IllegalArgumentException.class,()->judge.parse(scores().put("overall",6),gold,"依据"));
        assertThrows(IllegalArgumentException.class,()->judge.parse(scores().put("overall","4"),gold,"依据"));
        var n = scores();
        n.putArray("required");
        assertThrows(IllegalArgumentException.class,()->judge.parse(n,gold,"依据"));
        n.putArray("required").add(false);
        assertEquals("FAIL",judge.parse(n,gold,"依据").verdict());
    }

    /** 同样的临界分在盲评中预警，在金标中失败，未配置裁判单列为错误。 */
    @Test void borderlineIsWarningOnlyForBlindReviews() {
        var n = scores().put("relevance",3);
        assertEquals("FAIL",judge.parse(n,gold,"依据").verdict());
        n.putArray("required");
        n.putArray("prohibited");
        assertEquals("WARN",judge.parse(n,null,"依据").verdict());
        assertEquals("ERROR",judge.judge("问题","答复","",gold).verdict());
    }

    /** 验证选定维度和两个阈值来自同一个版本，低分维度移除后仍需满足行为约束。 */
    @Test void appliedPolicyControlsDimensionsAndThresholds(){
        var p=new JudgePolicies.Policy(3,"独立判定","test",ModelJudge.PROMPT,java.util.Set.of("overall"),5,4,10,true);
        var n=scores().put("relevance",1);
        assertEquals("PASS",judge.parse(n,gold,"依据",p).verdict());
        n.putArray("required").add(false);
        assertEquals("FAIL",judge.parse(n,gold,"依据",p).verdict());
        n.putArray("required");
        n.putArray("prohibited");
        assertEquals("WARN",judge.parse(n.put("overall",4),null,"依据",p).verdict());
        assertEquals("FAIL",judge.parse(n.put("overall",3),null,"依据",p).verdict());
    }
}
