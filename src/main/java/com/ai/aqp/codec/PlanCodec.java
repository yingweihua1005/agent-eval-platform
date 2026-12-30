package com.ai.aqp.codec;

import com.ai.aqp.dto.RunPlan;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 统一读写评测计划和证据的 JSON，并计算用于提交确认的计划摘要。
 *
 * <p>计划及证据的稳定 JSON 编码。隔离 MVC 序列化设置，保留旧计划摘要兼容性。</p>
 */
public final class PlanCodec {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** 限制实例化，统一通过静态方法编解码计划和计算摘要。 */
    private PlanCodec() {
    }

    /**
     * 序列化计划或证据。
     *
     * @param value 待保存的计划或证据对象
     * @return 按固定配置编码的 JSON 文本
     */
    public static String encode(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("评测记录编码失败", e);
        }
    }

    /**
     * 将持久化内容还原为目标类型的对象。
     *
     * <p>从数据库 JSON 恢复强类型快照，不依赖 MySQL 保存的键顺序。</p>
     *
     * @param <T> 要还原的对象类型
     * @param data 持久化的 JSON 原文
     * @param type 反序列化目标类型
     * @return 目标类型的对象
     */
    public static <T> T decode(String data, Class<T> type) {
        try {
            return JSON.readValue(data, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法读取评测记录", e);
        }
    }

    /**
     * 计算执行计划摘要。
     *
     * <p>摘要绑定靶场、判分版本和完整输入，供提交时检测变化。</p>
     *
     * @param plan 已冻结的执行计划
     * @return 执行计划摘要
     */
    public static String digest(RunPlan plan) {
        try {
            byte[] bytes = encode(plan).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
