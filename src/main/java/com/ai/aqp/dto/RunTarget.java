package com.ai.aqp.dto;

/**
 * 评测批次绑定的服务与判分器。
 *
 * <p>允许展示的评测目标信息，不包含任何登录凭据。</p>
 *
 * @param build 构建标识
 * @param agentPort 服务端口
 * @param grader 判分器版本
 */
public record RunTarget(String build, int agentPort, String grader) {
}
