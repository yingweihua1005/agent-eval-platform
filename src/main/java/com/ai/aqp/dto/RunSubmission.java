package com.ai.aqp.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 待确认的批次提交内容。
 *
 * <p>提交时携带预检摘要，服务端重新计算并比对。</p>
 *
 * @param request 已预检的运行请求
 * @param planDigest 预检返回的计划摘要
 */
public record RunSubmission(@Valid @NotNull RunRequest request, @NotBlank String planDigest) {
}
