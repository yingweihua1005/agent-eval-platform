package com.ai.aqp.runner;

import com.ai.aqp.grader.ModelJudge;
import com.ai.aqp.codec.PlanCodec;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 重判派发审计必须使用真实裁判请求的用户消息。 */
class AicsRegradeTest {
    /** 即使没有工具也需要保留投影中的空字段。 */
    @Test
    void projectionIncludesEmptyEvidence() {
        var payload=PlanCodec.decode(ModelJudge.projection("问题","答复","",null,""),
                com.fasterxml.jackson.databind.JsonNode.class);
        assertEquals(4,payload.size());
        assertEquals("",payload.required("tools").textValue());
        assertEquals("",payload.required("evidence").textValue());
        assertEquals("答复",payload.required("answer").textValue());
    }
}
