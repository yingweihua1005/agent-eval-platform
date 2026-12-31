package com.ai.aqp.dto;

/**
 * 评测批次绑定的服务与判分器。
 *
 * <p>允许展示的评测目标信息，不包含任何登录凭据。</p>
 *
 * @param build 构建标识
 * @param agentPort 服务端口
 * @param grader 判分器版本
 * @param protocol 客服部署的协议，旧部署省略
 */
public record RunTarget(String build, int agentPort, String grader,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        String protocol) {
    /** 旧协议保留原格式。
     * @param build 构建标识
     * @param agentPort 回环端口
     * @param grader 判分器版本
     */
    public RunTarget(String build,int agentPort,String grader) {
        this(build,agentPort,grader,null);
    }
}
