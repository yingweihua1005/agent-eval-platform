package com.ai.aqp.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** 提交时携带预检摘要，服务端重新计算并比对。 */
public record RunSubmission(@Valid @NotNull RunRequest request, @NotBlank String planDigest) {
}
