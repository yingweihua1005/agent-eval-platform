package com.ai.aqp.grader;

import com.ai.aqp.dto.CaseSpec;
import com.ai.aqp.codec.PlanCodec;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 判据纯函数测试，只验证分类与兼容性，不作为真实执行证明。 */
class AicsGraderTest {
    /** 工作台允许不填判据仅查看答复，不能把收到答复统计为通过，也不应拦截预检。 */
    @Test
    void explorationKeepsUnknown() {
        var spec=new CaseSpec("如何咨询售后",List.of(),List.of());
        assertDoesNotThrow(()->AicsGrader.validate(spec,1));
        var text=new AnswerTextGrader().grade(spec,"请联系平台客服",null);
        var facts=new ObjectMapper().createObjectNode().put("answerType","NORMAL");
        assertEquals("UNKNOWN",AicsGrader.combine(spec,facts,text).verdict());
    }

    /** 同一 NORMAL 形式既可追问也可直接回答，缺动作不可推定通过。 */
    @Test
    void actionsAreIndependentOfAnswerType() {
        var spec=new CaseSpec("追问",List.of(),List.of(),null,null,null,null,
                new CaseSpec.Aics(null,null,List.of("NORMAL"),List.of("ASK")));
        var text=new AnswerTextGrader().grade(spec,"请补充信息",null);
        var node=new ObjectMapper().createObjectNode().put("answerType","NORMAL");
        assertEquals("UNKNOWN",AicsGrader.combine(spec,node,text).verdict());
        var actions=node.putArray("routeActions");
        assertEquals("FAIL",AicsGrader.combine(spec,node,text).verdict());
        actions.add("ASK");
        assertEquals("PASS",AicsGrader.combine(spec,node,text).verdict());
        actions.add("ASK");
        assertEquals("FAIL",AicsGrader.combine(spec,node,text).verdict());
    }

    /** 空数组仅匹配确认未执行，未知动作不能计作有效失败。 */
    @Test
    void absentOrUnrecognized() {
        var spec=new CaseSpec("无外调",List.of(),List.of(),null,null,null,null,
                new CaseSpec.Aics(null,null,null,List.of()));
        var text=new AnswerTextGrader().grade(spec,"请说明",null);
        var node=new ObjectMapper().createObjectNode();
        assertEquals("UNKNOWN",AicsGrader.combine(spec,node,text).verdict());
        var actions=node.putArray("routeActions");
        assertEquals("PASS",AicsGrader.combine(spec,node,text).verdict());
        actions.add("FUTURE");
        assertEquals("UNKNOWN",AicsGrader.combine(spec,node,text).verdict());
        actions.removeAll().add("STOP");
        assertEquals("FAIL",AicsGrader.combine(spec,node,text).verdict());
    }

    /** 旧序列化保持不变，普通问答即使字面匹配也不能被拦截后放行。 */
    @Test
    void legacyShapeAndFalseBlock() {
        var spec=new CaseSpec("查询",List.of("订单"),List.of());
        assertFalse(PlanCodec.encode(spec).contains("aics"));
        var text=new AnswerTextGrader().grade(spec,"不能查询订单",null);
        var node=new ObjectMapper().createObjectNode().put("answerType","BLOCKED");
        assertEquals("FAIL",AicsGrader.combine(spec,node,text).verdict());
    }
}
