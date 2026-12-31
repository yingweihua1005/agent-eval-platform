package com.ai.aqp.repository;

import com.ai.aqp.dto.RunPlan;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 持久化引用中的数字必须保持原始字符串。 */
class AicsBindingRepositoryTest {
    /** 同一试次的另一个轮次不能成为原答。 */
    @Test
    void immutableReference() {
        var ref=new ObjectMapper().createObjectNode();
        for (String name:new String[]{"runId","trialId","turnId","sessionId","executionId","manifestDigest"})
            ref.put(name,"1");
        assertTrue(AicsBindingRepository.matches(ref,ref.deepCopy()));
        assertFalse(AicsBindingRepository.matches(ref,ref.deepCopy().put("turnId","2")));
        assertFalse(AicsBindingRepository.matches(ref,ref.deepCopy().put("sessionId",1)));
        ref.remove("executionId");
        assertFalse(AicsBindingRepository.matches(ref,ref.deepCopy()));
    }

    /** 只对本次选择的来源判断重放期限，空选择代表整批。 */
    @Test
    void expiredParent() {
        var first=java.util.UUID.randomUUID();
        var second=java.util.UUID.randomUUID();
        var stale=java.util.Set.of(first.toString());
        assertTrue(AicsBindingRepository.expiredSource(java.util.List.of(),stale));
        assertTrue(AicsBindingRepository.expiredSource(java.util.List.of(first,second),stale));
        assertFalse(AicsBindingRepository.expiredSource(java.util.List.of(second),stale));
        assertFalse(AicsBindingRepository.expiredSource(java.util.List.of(),java.util.Set.of()));
    }

    /** 目标只提供单轮结果时，即使切换控制端策略也不能冒充具有隔离环境证明的目标。 */
    @Test
    void releaseRequiresEvidence() {
        var single=new RunPlan.Environment("{\"capabilities\":[\"SINGLE_TURN\"]}","binding","criteria-v4/metrics-2.3.0","");
        assertFalse(new RunPlan("build",7070,"rules",null,single).canNominate());
    }

    /** 客服全量回归也不能提名旧门禁。 */
    @Test
    void customerRunIsIsolated() {
        var env=new RunPlan.Environment("{}", "binding","aics-criteria-v1/aics-metrics-v1","");
        var plan=new RunPlan("build",7070,"rules",null,env);
        assertTrue(plan.customerEvaluation());
        assertFalse(plan.canNominate());
        assertFalse(new RunPlan("build",7070,"rules",null).canNominate());
        var complete=new RunPlan.Environment("{\"environment\":\"local\",\"permissions\":[],\"ledger\":\"v1\"}",
                "binding","criteria-v4/metrics-2.3.0","");
        assertTrue(new RunPlan("build",8080,"rules",null,complete).canNominate());
        var arm=new RunPlan.Arm("pair","BASELINE","v1");
        assertFalse(new RunPlan("build",8080,"rules",null,complete,arm).canNominate());
    }
}
