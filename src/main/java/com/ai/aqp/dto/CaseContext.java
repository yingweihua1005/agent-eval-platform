package com.ai.aqp.dto;

import jakarta.validation.constraints.Size;

/**
 * 用例的业务背景与标注依据。
 *
 * <p>标注侧元数据不发送给 Agent，初态描述不代表已装载真实业务夹具。</p>
 *
 * @param external 外部来源标识
 * @param initial 业务初始状态
 * @param intent 预期意图
 * @param tags 分类标签
 * @param basis 标注依据
 * @param risk 风险等级
 */
public record CaseContext(@Size(max=160) String external, @Size(max=500) String initial,
                          @Size(max=160) String intent, @Size(max=128) String tags,
                          @Size(max=512) String basis, @Size(max=32) String risk) {}
