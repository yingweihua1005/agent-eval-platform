package com.ai.aqp.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * 创建固定题集的请求。
 *
 * <p>保存固定题集的有序输入，同一组修订可重复用于日常回归。</p>
 *
 * @param title 题集名称
 * @param items 按顺序收录的用例
 */
public record SuiteRequest(
        @NotBlank @Size(max = 80) String title,
        @NotEmpty @Size(max = 50) List<@NotNull @Valid CaseItem> items) {
}
