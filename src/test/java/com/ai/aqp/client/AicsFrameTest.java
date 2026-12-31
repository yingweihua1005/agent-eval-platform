package com.ai.aqp.client;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

/** 独立验证帧解码契约。示例只是协议输入，不作为客服执行证据。 */
class AicsFrameTest {
    /** 守卫版本、提示摘要以及授权代次均必须和计划一致。 */
    @Test
    void compareActualVersions() {
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        var plan=json.createObjectNode().put("grantVersion",1).put("promptsDigest","a".repeat(64));
        var facts=json.createObjectNode().put("grantVersion",1).put("versionState","MATCH");
        assertFalse(AicsClient.versionsMatch(plan,facts));
        plan.putObject("components").put("guardVersion",9);
        var versions=facts.putObject("executionVersions").put("guardVersion",9).put("mainPrompt","a".repeat(64));
        plan.withObject("/components").withObject("/models").put("primary","c".repeat(64));
        facts.withObject("/usage").putArray("stages").addObject().put("stage","MAIN").put("calls",1);
        assertFalse(AicsClient.versionsMatch(plan,facts));
        versions.withObject("/models").put("MAIN","d".repeat(64));
        assertFalse(AicsClient.versionsMatch(plan,facts));
        versions.withObject("/models").put("MAIN","c".repeat(64));
        assertTrue(AicsClient.versionsMatch(plan,facts));
        versions.put("guardVersion",10);
        assertFalse(AicsClient.versionsMatch(plan,facts));
        versions.put("guardVersion",9).put("mainPrompt","b".repeat(64));
        assertFalse(AicsClient.versionsMatch(plan,facts));
        versions.put("mainPrompt","a".repeat(64));
        facts.put("grantVersion",2);
        assertFalse(AicsClient.versionsMatch(plan,facts));
    }

    /** 不完整的计量不能被标记为完整或作为实测零。 */
    @Test
    void usageCannotInventCoverage() {
        var fact=new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("executionId","execution");
        assertNull(AicsClient.usage(fact));
        var counts=fact.putObject("usage").put("calls",3).put("reported",2)
                .put("input",4).put("output",7).put("state","COMPLETE");
        assertNull(AicsClient.usage(fact));
        counts.put("state","PARTIAL");
        assertEquals(2,AicsClient.usage(fact).reported());
        assertEquals(3,AicsClient.usage(fact).calls());
        counts.put("reported",2.5);
        assertNull(AicsClient.usage(fact));
        counts.put("reported",2);
        counts.remove("input");
        assertNull(AicsClient.usage(fact));
    }
    /** 重复序号及心跳不推进，缺口保留最后连续位点，串轮拒绝。 */
    @Test
    void sequenceAndIdentity() throws Exception {
        var cursor=new AtomicLong();
        String status="data:{\"turnId\":1,\"seq\":1,\"type\":\"status\"}\n\n";
        String beat="data:{\"turnId\":1,\"seq\":0,\"type\":\"heartbeat\"}\n\n";
        String gap="data:{\"turnId\":1,\"seq\":3,\"type\":\"delta\"}\n\n";
        String terminal="data:{\"turnId\":1,\"seq\":2,\"type\":\"terminal\",\"payload\":\"{\\\"status\\\":\\\"SUCCEEDED\\\"}\"}\n\n";
        assertEquals("",AicsClient.frames(input(status+beat+status+gap),"1",cursor));
        assertEquals(1,cursor.get());
        assertEquals("SUCCEEDED",AicsClient.frames(input(terminal),"1",cursor));
        assertEquals(2,cursor.get());
        assertThrows(java.io.IOException.class,()->AicsClient.frames(input(terminal),"2",cursor));
    }

    /**
     * 仅为解码器提供 UTF-8 字节输入。
     * @param text 帧原文
     * @return 可一次性读取的字节流
     */
    private ByteArrayInputStream input(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }
}
