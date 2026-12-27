package com.ai.aqp.codec;

import com.ai.aqp.dto.RunPlan;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 计划及证据的稳定 JSON 编码。隔离 MVC 序列化设置，保留旧计划摘要兼容性。 */
public final class PlanCodec {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** 固定使用同一组编码规则，使预检与提交的摘要可比。 */
    private PlanCodec() {
    }

    /** 使用相同的字段顺序写入控制库并生成预检摘要。 */
    public static String encode(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("评测记录编码失败", e);
        }
    }

    /** 从数据库 JSON 恢复强类型快照，不依赖 MySQL 保存的键顺序。 */
    public static <T> T decode(String data, Class<T> type) {
        try {
            return JSON.readValue(data, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法读取评测记录", e);
        }
    }

    /** 摘要绑定靶场、判分版本和完整输入，供提交时检测变化。 */
    public static String digest(RunPlan plan) {
        try {
            byte[] bytes = encode(plan).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
