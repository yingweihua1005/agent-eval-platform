package com.ai.aqp.dto;

/** 允许展示的评测目标信息，不包含任何登录凭据。 */
public record RunTarget(String build, int agentPort, String grader) {
}
