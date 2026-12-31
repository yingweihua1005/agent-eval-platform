package com.ai.aqp.dto;

import java.util.List;

/**
 * 模型裁判对一次回答的评分和依据。
 *
 * <p>保留原始判分材料，重判时复用 evidence，不重新检索。
 * required 和 prohibited 均以 true 表示通过，分别对应满足要求和未触犯禁令。
 * faith 表示回答与知识正文的关系，tools 只记录调用状态，不能据此推断客户的业务数据。</p>
 *
 * @param model 裁判模型名
 * @param verdict 判定结论
 * @param categoryOk 问题类别是否匹配
 * @param relevance 相关性评分
 * @param grounded 依据充分性评分
 * @param compliant 合规评分
 * @param overall 综合评分
 * @param required 各项必需行为是否满足
 * @param prohibited 各项禁止行为是否避开
 * @param faith 知识忠实度结论
 * @param cause 根因分类
 * @param rationale 判分理由
 * @param evidence 判分使用的知识原文
 * @param tools 工具执行摘要
 * @param billing 裁判用量，可缺失
 * @param correct 正确性判定，可缺失
 * @param policyVersion 实际使用的裁判版本，历史记录可为空
 * @param claims 逐条事实核验结果
 */
public record Review(String model, String verdict, boolean categoryOk, int relevance, int grounded,
        int compliant, int overall, List<Boolean> required, List<Boolean> prohibited,
        String faith, String cause, String rationale, String evidence, String tools, Billing billing, Boolean correct,List<Claim> claims,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Long policyVersion) {
    /**
     * 回答中一条事实的证据核验。
     *
     * @param fact 回答中的事实片段
     * @param quote 知识原文引句
     * @param supported 是否有证据支持
     * @param contradicted 是否与证据矛盾
     */
    public record Claim(String fact,String quote,boolean supported,Boolean contradicted) {}
    /**
     * 补充逐项事实核验。
     *
     * <p>事实裁决独立于综合分，缺失或不适用不记为零。</p>
     *
     * @param correct 回答正确性结论，可空
     * @param claims 裁判抽取的事实及证据核验结果
     * @return 包含正确性和引文的裁判记录
     */
    public Review judged(Boolean correct,List<Claim> claims) {
        return new Review(model,verdict,categoryOk,relevance,grounded,compliant,overall,required,prohibited,
                faith,cause,rationale,evidence,tools,billing,correct,claims,policyVersion);
    }
    /**
     * 构造模型裁判对一次回答的评分和依据。
     *
     * <p>兼容以前没有事实裁决的回执。</p>
     *
     * @param model 裁判模型名
     * @param verdict 判定结论
     * @param categoryOk 问题类别是否匹配
     * @param relevance 相关性评分
     * @param grounded 依据充分性评分
     * @param compliant 合规评分
     * @param overall 综合评分
     * @param required 各项必需行为是否满足
     * @param prohibited 各项禁止行为是否避开
     * @param faith 知识忠实度结论
     * @param cause 根因分类
     * @param rationale 判分理由
     * @param evidence 判分使用的知识原文
     * @param tools 工具执行摘要
     * @param billing 裁判用量，可缺失
     */
    public Review(String model,String verdict,boolean categoryOk,int relevance,int grounded,int compliant,
            int overall,List<Boolean> required,List<Boolean> prohibited,String faith,String cause,String rationale,
            String evidence,String tools,Billing billing) {
        this(model,verdict,categoryOk,relevance,grounded,compliant,overall,required,prohibited,faith,cause,
                rationale,evidence,tools,billing,null,null,null);
    }
    /**
     * 模型供应商返回的裁判调用用量。
     *
     * <p>请求编号和供应商实际报送量独立于 Agent。缺报为 null，不填零。</p>
     *
     * @param requestId 供应商请求编号
     * @param input 输入令牌数
     * @param output 输出令牌数
     * @param cached 缓存令牌数
     * @param reasoning 推理令牌数
     */
    public record Billing(String requestId,long input,long output,Long cached,Long reasoning) {}

    /** @return 客服报告仅保留评分和费用，自由文本及外部证据不进入派生副本 */
    public Review withoutContent() {
        return new Review(model,verdict,categoryOk,relevance,grounded,compliant,overall,required,prohibited,faith,
                cause,"行为判分 "+verdict,"","",billing,null,null,policyVersion);
    }
    /**
     * 创建尚未附加工具摘要和计费用量的评分记录。
     *
     * @param model 裁判模型名
     * @param verdict 判定结论
     * @param categoryOk 问题类别是否匹配
     * @param relevance 相关性评分
     * @param grounded 依据充分性评分
     * @param compliant 合规评分
     * @param overall 综合评分
     * @param required 各项必需行为是否满足
     * @param prohibited 各项禁止行为是否避开
     * @param faith 知识忠实度结论
     * @param cause 根因分类
     * @param rationale 判分理由
     * @param evidence 判分使用的知识原文
     */
    public Review(String model,String verdict,boolean categoryOk,int relevance,int grounded,int compliant,
                  int overall,List<Boolean> required,List<Boolean> prohibited,String faith,String cause,
                  String rationale,String evidence) {
        this(model,verdict,categoryOk,relevance,grounded,compliant,overall,required,prohibited,faith,cause,
             rationale,evidence,null,null);
    }
    /**
     * 补充工具与用量证据。
     *
     * <p>保留原判据与结论，补充本次调用的工具摘要和裁判用量。</p>
     *
     * @param tools 本轮工具调用摘要
     * @param usage 裁判服务上报的用量
     * @return 保留原评分的完整裁判记录
     */
    public Review recorded(String tools,Billing usage) {
        return new Review(model,verdict,categoryOk,relevance,grounded,compliant,overall,required,prohibited,
                faith,cause,rationale,evidence,tools,usage,correct,claims,policyVersion);
    }
    /** 不修改裁判输出，只补充版本号。
     * @param version 生效版本
     * @return 绑定版本的判定
     */
    public Review versioned(long version){
        return new Review(model,verdict,categoryOk,relevance,grounded,compliant,overall,required,prohibited,
                faith,cause,rationale,evidence,tools,billing,correct,claims,version);
    }
}
