package com.ai.aqp.dto;

/**
 * 提交后用于复现评测的执行计划。
 *
 * @param build 被测构建标识
 * @param agentPort 被测服务端口
 * @param grader 判分器版本
 * @param request 原始运行请求
 * @param environment 冻结的执行环境
 * @param comparison 双版本归属，普通批次为空
 */
public record RunPlan(String build, int agentPort, String grader, RunRequest request,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        Environment environment,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        Arm comparison) {
    /** @return 是否为客服专用批次 */
    public boolean customerEvaluation() {
        return signedTrial(environment);
    }

    /**
     * 识别需要逐试次核签和核账的历史计划，按冻结版本解码，不使用当前服务启动参数。
     * @param frozen 原批次的环境，早期计划可为空
     * @return 是否使用客服签名回执
     */
    public static boolean signedTrial(Environment frozen) {
        return frozen!=null && "aics-criteria-v1/aics-metrics-v1".equals(frozen.policy());
    }

    /**
     * 核对全量候选所需的隔离环境、权限及账本声明。实际发布复核还要逐条匹配执行回执。
     * @return 非对比批次且冻结清单提供所需证明，缺少清单的历史批次只能查看
     */
    public boolean canNominate() {
        if (comparison!=null || environment==null || environment.agent()==null || environment.agent().isBlank()) return false;
        var manifest=com.ai.aqp.codec.PlanCodec.decode(environment.agent(),com.fasterxml.jackson.databind.JsonNode.class);
        return manifest!=null && manifest.hasNonNull("environment")
                && manifest.hasNonNull("permissions") && manifest.hasNonNull("ledger");
    }

    /**
     * 批次在双版本实验中的归属。
     *
     * <p>普通回归不设置该字段，旧计划摘要保持兼容。</p>
     *
     * @param id 实验编号
     * @param side 基线侧或候选侧
     * @param versionId 冻结版本编号
     */
    public record Arm(String id,String side,String versionId) {}

    /**
     * 构造提交后用于复现评测的执行计划。
     *
     * <p>普通计划不参与预配对。</p>
     *
     * @param build 被测构建标识
     * @param agentPort 被测服务端口
     * @param grader 判分器版本
     * @param request 原始运行请求
     * @param environment 冻结的执行环境
     */
    public RunPlan(String build,int agentPort,String grader,RunRequest request,Environment environment) {
        this(build,agentPort,grader,request,environment,null);
    }

    /**
     * 构造提交后用于复现评测的执行计划。
     *
     * <p>旧计划保持原始编码，不能补签。</p>
     *
     * @param build 被测构建标识
     * @param agentPort 被测服务端口
     * @param grader 判分器版本
     * @param request 原始运行请求
     */
    public RunPlan(String build,int agentPort,String grader,RunRequest request) {
        this(build,agentPort,grader,request,null);
    }
    /**
     * 用于判断两次运行是否可比的环境快照。
     *
     * <p>agent 是签名覆盖的原始配置，binding 绑定工作身份和裁判地址，不保存凭据。</p>
     *
     * @param agent Agent 签名覆盖的配置
     * @param binding 身份和裁判地址的绑定信息
     * @param policy 策略信息
     * @param keyId 客服清单签名代次
     * @param proof 原始清单签名
     * @param judge 裁判配置
     */
    public record Environment(String agent,String binding,String policy,String judge,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            String keyId,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            String proof) {
        /** 兼容历史计划，不补签。
         * @param agent 原始清单
         * @param binding 绑定
         * @param policy 策略
         * @param judge 裁判
         */
        public Environment(String agent,String binding,String policy,String judge) {
            this(agent,binding,policy,judge,null,null);
        }
    }

    /**
     * 判断本次执行能否作为计划内的可信证据。沿用问答客户端的验签结论，要求构建一致且回执中的快照与冻结的非空原文完全相同。
     *
     * @param trace 本次问答的会话标识及执行证据
     * @return 执行轨迹是否符合本计划的来源要求
     */
    public boolean accepts(AgentTrace trace) {
        return environment!=null && !environment.agent().isBlank() && trace!=null && trace.trusted(build)
                && environment.agent().equals(trace.receipt().snapshot());
    }
}
