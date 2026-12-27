package com.ai.aqp.dto;

import java.util.List;

/**
 * 保留原始判分材料，重判时复用 evidence，不重新检索。
 * required 和 prohibited 均以 true 表示通过，分别对应满足要求和未触犯禁令。
 * faith 表示回答与知识正文的关系，tools 只记录调用状态，不能据此推断客户的业务数据。
 */
public record Review(String model, String verdict, boolean categoryOk, int relevance, int grounded,
        int compliant, int overall, List<Boolean> required, List<Boolean> prohibited,
        String faith, String cause, String rationale, String evidence, String tools, Billing billing, Boolean correct,List<Claim> claims) {
    /** 裁判抽取的政策事实与逐字引文，控制端再次核对两个片段确实来自原答和知识正文。 */
    public record Claim(String fact,String quote,boolean supported,Boolean contradicted) {}
    /** 事实裁决独立于综合分，缺失或不适用不记为零。 */
    public Review judged(Boolean correct,List<Claim> claims) {
        return new Review(model,verdict,categoryOk,relevance,grounded,compliant,overall,required,prohibited,
                faith,cause,rationale,evidence,tools,billing,correct,claims);
    }
    /** 兼容以前没有事实裁决的回执。 */
    public Review(String model,String verdict,boolean categoryOk,int relevance,int grounded,int compliant,
            int overall,List<Boolean> required,List<Boolean> prohibited,String faith,String cause,String rationale,
            String evidence,String tools,Billing billing) {
        this(model,verdict,categoryOk,relevance,grounded,compliant,overall,required,prohibited,faith,cause,
                rationale,evidence,tools,billing,null,null);
    }
    /** 请求编号和供应商实际报送量独立于 Agent。缺报为 null，不填零。 */
    public record Billing(String requestId,long input,long output,Long cached,Long reasoning) {}
    /** 创建尚未附加工具摘要和计费用量的评分记录。 */
    public Review(String model,String verdict,boolean categoryOk,int relevance,int grounded,int compliant,
                  int overall,List<Boolean> required,List<Boolean> prohibited,String faith,String cause,
                  String rationale,String evidence) {
        this(model,verdict,categoryOk,relevance,grounded,compliant,overall,required,prohibited,faith,cause,
             rationale,evidence,null,null);
    }
    /** 保留原判据与结论，补充本次调用的工具摘要和裁判用量。 */
    public Review recorded(String tools,Billing usage) {
        return new Review(model,verdict,categoryOk,relevance,grounded,compliant,overall,required,prohibited,
                faith,cause,rationale,evidence,tools,usage,correct,claims);
    }
}
