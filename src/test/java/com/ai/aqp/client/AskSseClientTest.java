package com.ai.aqp.client;

import static com.ai.aqp.codec.PlanCodec.encode;
import static org.junit.jupiter.api.Assertions.*;

import com.ai.aqp.dto.AgentTrace;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 验证问答事件解析、异常流识别和会话读回核验。 */
class AskSseClientTest {

    static final String SESSION = UUID.randomUUID().toString();
    static final String TURN = UUID.randomUUID().toString();
    static final String START = "event:start\r\ndata:" + encode(new AgentTrace(SESSION, TURN, 2, false)) + "\r\n\r\n";
    static final String END = "event:done\ndata:{\"sessionId\":\"" + SESSION + "\",\ndata:\"answer\":\"查订单\"}\n\n";
    static final String QUESTION = "查订单";

    /**
     * 将模拟事件帧按 UTF-8 交给实际的 SSE 解码器。
     *
     * @param frames 待解析的 SSE 事件文本
     * @return 解码得到的回答与执行轨迹
     */
    AgentReply parse(String frames) {
        return AskSseClient.decodeStream(new ByteArrayInputStream(frames.getBytes(StandardCharsets.UTF_8)));
    }

    /** 即使增量与最终回答不同，也只采信 done，对账前保持未核实。 */
    @Test
    void modelOutputOnly() {
        var result = parse(":keepalive\r\n\r\n" + START + "event:delta\ndata:{\"text\":\"撤销\"}\n\n" + END);
        assertNull(result.error());
        assertFalse(result.verified());
        assertEquals("查订单", result.answer());
        assertEquals(TURN, result.trace().turnId());
        assertEquals(2, result.trace().attemptNo());
    }

    /** 缺帧、重复终态、会话不符或载荷损坏时一律返回协议错误。 */
    @Test
    void noGuessOnBrokenStream() {
        for (String bad : List.of("", START, END, START + START + END, START + END + END, START + END.strip(),
                START + END.replace(SESSION, TURN), START + "event:error\ndata:{}\n\n", START + "event:done\ndata:bad\n\n")) {
            assertNotNull(parse(bad).error(), bad);
        }
    }

    /** 问答内容和尝试编号必须与历史记录同时匹配。 */
    @Test
    void answerMustMatchStoredAttempt() {
        var result = parse(START + END);
        var history = new ObjectMapper().createObjectNode().put("sessionId", SESSION);
        var messages = history.putArray("messages");
        messages.addObject().put("role", "user").put("turnId", TURN).put("attemptNo", 2).put("content", QUESTION);
        var answer = messages.addObject().put("role", "assistant").put("turnId", TURN)
                .put("attemptNo", 2).put("content", result.answer());
        assertTrue(AskSseClient.matches(history, QUESTION, result));
        answer.put("attemptNo", 1);
        assertFalse(AskSseClient.matches(history, QUESTION, result));
        answer.put("attemptNo", 2).put("content", "不同的答复");
        assertFalse(AskSseClient.matches(history, QUESTION, result));
    }
}
