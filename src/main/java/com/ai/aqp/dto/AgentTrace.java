package com.ai.aqp.dto;

/**
 * 单次问答的执行轨迹。
 *
 * <p>Agent 返回的会话、轮次与尝试编号，用于诊断精确定位。</p>
 *
 * @param sessionId 会话编号
 * @param turnId 轮次编号
 * @param attemptNo 该轮尝试序号
 * @param replayed 是否重放历史回答
 * @param usage 诊断用量，可缺失
 * @param source 执行来源分类
 * @param receipt Agent 签发的执行回执
 */
public record AgentTrace(String sessionId, String turnId, int attemptNo, boolean replayed,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        Usage usage,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        String source, Receipt receipt) {
    /**
     * 用于核验执行来源的回执。
     *
     * @param environment 运行环境标识
     * @param build 构建摘要
     * @param tools 工具调用摘要
     * @param proof 回执签名
     * @param snapshot 运行配置快照
     * @param facts 过程判分所需的事实原文
     */
    public record Receipt(String environment,String build,String tools,String proof,String snapshot,String facts) {
        /**
         * 构造用于核验执行来源的回执。
         *
         * <p>兼容存量报告，缺少 v2 事实时不能参与过程判定。</p>
         *
         * @param environment 运行环境标识
         * @param build 构建摘要
         * @param tools 工具调用摘要
         * @param proof 回执签名
         */
        public Receipt(String environment,String build,String tools,String proof) {
            this(environment,build,tools,proof,null,null);
        }
    }

    /**
     * 读取已标记为可信的非重放回执中的过程事实。构建比对使用回执自身的值，目标版本由调用方另行核对。
     *
     * @return 回执或事实缺失、来源不可信时返回缺失节点。事实存在但 JSON 无法解析时抛出 IllegalStateException
     */
    public com.fasterxml.jackson.databind.JsonNode facts() {
        if (receipt==null || receipt.facts()==null || !trusted(receipt.build()))
            return com.fasterxml.jackson.databind.node.MissingNode.getInstance();
        return com.ai.aqp.codec.PlanCodec.decode(receipt.facts(),com.fasterxml.jackson.databind.JsonNode.class);
    }
    /**
     * 判断执行来源和构建是否满足可信判定条件。
     *
     * <p>调用方先完成验签。此处检查来源分类、重放标志、回执是否存在以及构建是否匹配。</p>
     *
     * @param build 被测服务的构建标识
     * @return 执行来源和构建是否满足可信判定条件
     */
    public boolean trusted(String build) {
        return !replayed && "ISOLATED".equals(source) && receipt!=null && receipt.build().equals(build);
    }
    /**
     * 附加执行回执。
     *
     * @param receipt 本轮问答返回的执行回执
     * @return 保留原尝试标识的新轨迹
     */
    public AgentTrace withReceipt(Receipt receipt) {
        return new AgentTrace(sessionId,turnId,attemptNo,replayed,usage,source,receipt);
    }
    /**
     * 构造带诊断用量的尝试轨迹，暂不设置来源分类和执行回执。
     *
     * @param sessionId 会话编号
     * @param turnId 轮次编号
     * @param attemptNo 该轮尝试序号
     * @param replayed 是否重放历史回答
     * @param usage 诊断用量，可缺失
     */
    public AgentTrace(String sessionId,String turnId,int attemptNo,boolean replayed,Usage usage) {
        this(sessionId,turnId,attemptNo,replayed,usage,null,null);
    }

    /**
     * 按回放优先、模拟次之、其余未核验的顺序标记来源。返回的新轨迹清除回执，待验签通过后再附上。
     *
     * @param simulation 是否来自模拟服务
     * @return 按回放与模拟标志分类后的执行轨迹
     */
    public AgentTrace classify(boolean simulation) {
        return new AgentTrace(sessionId,turnId,attemptNo,replayed,usage,
                replayed?"REPLAY":simulation?"SIMULATION":"UNVERIFIED",null);
    }
    /**
     * 构造单次问答的执行轨迹。
     *
     * <p>仅凭 start 帧建立定位信息，暂不认定执行来源。</p>
     *
     * @param sessionId 会话编号
     * @param turnId 轮次编号
     * @param attemptNo 该轮尝试序号
     * @param replayed 是否重放历史回答
     */
    public AgentTrace(String sessionId,String turnId,int attemptNo,boolean replayed) {
        this(sessionId,turnId,attemptNo,replayed,null);
    }

    /**
     * 单次执行的耗时及模型用量。
     *
     * <p>用量只在精确匹配到同一尝试时记录。缺失值不能充当零成本。</p>
     *
     * @param executionId 诊断执行编号
     * @param input 输入令牌数
     * @param output 输出令牌数
     * @param cached 命中缓存的令牌数
     * @param calls 模型调用次数
     * @param reported 已上报用量的调用次数
     * @param firstTextMs 首段文本延迟（毫秒）
     * @param totalMs Agent 总耗时（毫秒）
     * @param status 执行状态
     */
    public record Usage(String executionId,Long input,Long output,Long cached,int calls,int reported,
                        Long firstTextMs,Long totalMs,String status) {}
}
