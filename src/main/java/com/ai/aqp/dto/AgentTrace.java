package com.ai.aqp.dto;

/** Agent 返回的会话、轮次与尝试编号，用于诊断精确定位。 */
public record AgentTrace(String sessionId, String turnId, int attemptNo, boolean replayed,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        Usage usage,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        String source, Receipt receipt) {
    /** 回执携带隔离环境、制品摘要、工具摘要及对本次执行的签名。 */
    public record Receipt(String environment,String build,String tools,String proof,String snapshot,String facts) {
        /** 兼容存量报告，缺少 v2 事实时不能参与过程判定。 */
        public Receipt(String environment,String build,String tools,String proof) {
            this(environment,build,tools,proof,null,null);
        }
    }

    /** 只有经过控制端验签的事实才能用于过程评分，缺少字段不视为成功。 */
    public com.fasterxml.jackson.databind.JsonNode facts() {
        if (receipt==null || receipt.facts()==null || !trusted(receipt.build()))
            return com.fasterxml.jackson.databind.node.MissingNode.getInstance();
        return com.ai.aqp.codec.PlanCodec.decode(receipt.facts(),com.fasterxml.jackson.databind.JsonNode.class);
    }
    /** 仅认可已验签、未重放且与目标构建一致的隔离执行。 */
    public boolean trusted(String build) {
        return !replayed && "ISOLATED".equals(source) && receipt!=null && receipt.build().equals(build);
    }
    /** 暂存 SSE 回执，解析成功仍需对账和验签。 */
    public AgentTrace withReceipt(Receipt receipt) {
        return new AgentTrace(sessionId,turnId,attemptNo,replayed,usage,source,receipt);
    }
    /** 附加诊断用量，来源由后续核验确定。 */
    public AgentTrace(String sessionId,String turnId,int attemptNo,boolean replayed,Usage usage) {
        this(sessionId,turnId,attemptNo,replayed,usage,null,null);
    }

    /** 回放优先。测试服务必须显式标识，缺少环境证明的正常会话也不能自称真实隔离。 */
    public AgentTrace classify(boolean simulation) {
        return new AgentTrace(sessionId,turnId,attemptNo,replayed,usage,
                replayed?"REPLAY":simulation?"SIMULATION":"UNVERIFIED",null);
    }
    /** 仅凭 start 帧建立定位信息，暂不认定执行来源。 */
    public AgentTrace(String sessionId,String turnId,int attemptNo,boolean replayed) {
        this(sessionId,turnId,attemptNo,replayed,null);
    }

    /** 用量只在精确匹配到同一尝试时记录。缺失值不能充当零成本。 */
    public record Usage(String executionId,Long input,Long output,Long cached,int calls,int reported,
                        Long firstTextMs,Long totalMs,String status) {}
}
