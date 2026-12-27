package com.ai.aqp.dto;

/** 持久化计划，字段顺序参与旧版摘要计算。 */
public record RunPlan(String build, int agentPort, String grader, RunRequest request,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        Environment environment,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        Arm comparison) {
    /** 双版本实验的唯一归属。普通回归不设置该字段，旧计划摘要保持兼容。 */
    public record Arm(String id,String side,String versionId) {}

    /** 普通计划不参与预配对。 */
    public RunPlan(String build,int agentPort,String grader,RunRequest request,Environment environment) {
        this(build,agentPort,grader,request,environment,null);
    }

    /** 旧计划保持原始编码，不能补签。 */
    public RunPlan(String build,int agentPort,String grader,RunRequest request) {
        this(build,agentPort,grader,request,null);
    }
    /** agent 是签名覆盖的原始配置，binding 绑定工作身份和裁判地址，不保存凭据。 */
    public record Environment(String agent,String binding,String policy,String judge) {}

    /** 新计划必须逐次匹配签名、制品和实际环境，空快照绝不等价。 */
    public boolean accepts(AgentTrace trace) {
        return environment!=null && !environment.agent().isBlank() && trace!=null && trace.trusted(build)
                && environment.agent().equals(trace.receipt().snapshot());
    }
}
