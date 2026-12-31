package com.ai.aqp.codec;

import com.ai.aqp.client.AgentReply;
import com.ai.aqp.exception.EvaluationException;
import java.util.Map;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.MapPropertySource;
import static org.junit.jupiter.api.Assertions.*;

/** 控制库信封使用真实 JCE 实现，检查原文不入库与试次归属。 */
class AicsArchiveTest {
    /** 重写使用不同随机数，转存至其他试次后拒绝读取。 */
    @Test
    void boundToTrial() {
        var env=new StandardEnvironment();
        var random=new java.security.SecureRandom();
        env.getPropertySources().addFirst(new MapPropertySource("contract", Map.of(
                "AQP_AGENT_PROTOCOL",EvaluationWire.PROTOCOL,"AQP_AICS_PROJECT_KEY","contract",
                "AQP_AICS_SIGNING_KEY",Base64.getEncoder().encodeToString(random.generateSeed(32)),
                "AQP_AICS_STORAGE_KEY",Base64.getEncoder().encodeToString(random.generateSeed(32)))));
        var storage=new AicsArchive(env);
        var result=new AgentReply("含中文的原答",null,null,true);
        String envelope=storage.seal("one",result);
        assertFalse(envelope.contains(result.answer()));
        assertNotEquals(envelope,storage.seal("one",result));
        assertEquals(result,storage.open("one",envelope));
        String previous=env.getRequiredProperty("AQP_AICS_STORAGE_KEY");
        env.getPropertySources().addFirst(new MapPropertySource("rotation",Map.of(
                "AQP_AICS_STORAGE_KEY",Base64.getEncoder().encodeToString(random.generateSeed(32)),
                "AQP_AICS_STORAGE_KEY_ID","second","AQP_AICS_PREVIOUS_STORAGE_KEY_ID","initial",
                "AQP_AICS_PREVIOUS_STORAGE_KEY",previous)));
        var rotated=new AicsArchive(env);
        assertEquals(result,rotated.open("one",envelope));
        assertThrows(EvaluationException.class,()->storage.open("one",rotated.seal("one",result)));
        env.getPropertySources().addFirst(new MapPropertySource("revoke",Map.of("AQP_AICS_REVOKED_STORAGE_IDS","initial")));
        var revoked=new AicsArchive(env);
        assertThrows(EvaluationException.class,()->revoked.open("one",envelope));
        assertThrows(EvaluationException.class,()->storage.open("two",envelope));
        assertThrows(EvaluationException.class,()->storage.open("one",PlanCodec.encode(result)));
    }
}
