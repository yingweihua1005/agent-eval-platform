package com.ai.aqp.dto;

import jakarta.validation.constraints.Size;

/** 标注侧元数据不发送给 Agent，初态描述不代表已装载真实业务夹具。 */
public record CaseContext(@Size(max=160) String external, @Size(max=500) String initial,
                          @Size(max=160) String intent, @Size(max=128) String tags,
                          @Size(max=512) String basis, @Size(max=32) String risk) {}
