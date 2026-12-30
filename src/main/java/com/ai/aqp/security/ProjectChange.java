package com.ai.aqp.security;

import jakarta.validation.constraints.*;

/**
 * 修改当前控制库对应项目的展示信息。
 * @param key 项目编号
 * @param name 名称
 * @param description 数据边界说明
 * @param revision 编辑版本
 */
public record ProjectChange(@NotBlank @Size(max=36) String key,@NotBlank @Size(max=80) String name,
    @NotNull @Size(max=300) String description,@Min(1) long revision) {}
