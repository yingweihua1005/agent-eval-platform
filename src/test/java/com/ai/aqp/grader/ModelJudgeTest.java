package com.ai.aqp.grader;

import com.ai.aqp.config.JudgeProperties;
import com.ai.aqp.dto.GoldStandard;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 验证语义评分协议、知识支持判断及裁判故障的处理。 */
class ModelJudgeTest {
    private final ModelJudge judge = new ModelJudge(new JudgeProperties("", "", "test"));
    private final GoldStandard gold = new GoldStandard("售后",List.of("说明保修期"),List.of("虚构"),true);

    /** 构造字段齐全且各维度均通过的裁判结果，便于单独改变一项条件。 */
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
}
