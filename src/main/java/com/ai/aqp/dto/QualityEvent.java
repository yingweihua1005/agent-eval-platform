package com.ai.aqp.dto;

/** Agent 按事件确认的投递信封。
 * @param key 跨重启不变的事件编号
 * @param type 回答、失败或反馈
 * @param occurredMs 事件生成时刻，毫秒
 * @param ownerTag 用户代号，仅用于去重统计
 * @param sample 当时的脱敏快照
 */
public record QualityEvent(String key,String type,long occurredMs,String ownerTag,OnlineSample sample) {}
