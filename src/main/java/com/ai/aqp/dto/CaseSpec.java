package com.ai.aqp.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * 用于执行和判分的评测用例。
 *
 * <p>问题及文本规则，只有 question 可以发往 Agent。</p>
 *
 * @param question 发给 Agent 的问题
 * @param must 必须出现的文本
 * @param forbid 禁止出现的文本
 * @param gold 语义判分标准，可空
 * @param context 标注背景，可空
 * @param profile 用例维护信息，历史版本与临时题可空
 * @param criteria 结构化判据，可空
 * @param aics 客服协议的额外断言，历史用例省略
 */
public record CaseSpec(
        @NotBlank @Size(max = 8000) String question,
        @NotNull @Size(max = 24) List<@NotBlank @Size(max = 200) String> must,
        @NotNull @Size(max = 24) List<@NotBlank @Size(max = 200) String> forbid,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        @jakarta.validation.Valid GoldStandard gold,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        @jakarta.validation.Valid CaseContext context,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        @jakarta.validation.Valid Criteria criteria,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        @jakarta.validation.Valid Profile profile,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        @jakarta.validation.Valid Aics aics) {

    /**
     * 客服行为断言。未指定的字段不计分。
     * @param expectedInputGuard 输入守卫期望
     * @param expectedOutputGuard 输出守卫期望
     * @param expectedAnswerTypes 可接受回答类别，集合内取或
     * @param expectedRouteActions 无序动作列表，空列表明确要求没有动作
     */
    public record Aics(String expectedInputGuard, String expectedOutputGuard,
                       @Size(min=1,max=8) List<@NotBlank String> expectedAnswerTypes,
                       @Size(max=64) List<@NotBlank String> expectedRouteActions) {}

    /**
     * 兼容原题库和导入流程，旧摘要不包含空扩展。
     * @param question 原问题
     * @param must 必含词
     * @param forbid 禁用词
     * @param gold 行为金标
     * @param context 背景标注
     * @param criteria 结构化规则
     * @param profile 维护信息
     */
    public CaseSpec(String question,List<String> must,List<String> forbid,GoldStandard gold,
                    CaseContext context,Criteria criteria,Profile profile) {
        this(question,must,forbid,gold,context,criteria,profile,null);
    }

    /** 业务维护信息随修订进入快照，不发送给问答模型。
     * @param title 业务名称
     * @param category 已登记分类路径
     * @param type 用例类型
     * @param priority 测试优先级
     * @param owner 项目成员登录名
     * @param expiresAt 失效毫秒时间戳，空为不定期
     */
    public record Profile(@NotBlank @Size(max=120) String title,@Size(max=100) String category,
            @NotBlank @Size(max=40) String type,@NotBlank @jakarta.validation.constraints.Pattern(regexp="P[0-3]") String priority,
            @NotBlank @Size(max=40) String owner,@jakarta.validation.constraints.Positive Long expiresAt){}

    /** 保留既有无维护字段的快照结构。
     * @param question 原问题
     * @param must 必含词
     * @param forbid 禁用词
     * @param gold 人工标准
     * @param context 业务背景
     * @param criteria 结构化判据
     */
    public CaseSpec(String question,List<String> must,List<String> forbid,GoldStandard gold,CaseContext context,Criteria criteria){
        this(question,must,forbid,gold,context,criteria,null);
    }


    /**
     * 构造含标注背景的评测用例，未提供结构化判据时保留原有文本规则和可选金标。
     *
     * @param question 发给 Agent 的问题
     * @param must 必须出现的文本
     * @param forbid 禁止出现的文本
     * @param gold 语义判分标准，可空
     * @param context 标注背景，可空
     */
    public CaseSpec(String question,List<String> must,List<String> forbid,GoldStandard gold,CaseContext context) {
        this(question,must,forbid,gold,context,null);
    }

    /**
     * 判断用例是否具备可独立判分的条件。
     *
     * <p>统一用例保存、送审及冻结时的可执行判据检查。</p>
     *
     * @return 用例是否具备可独立判分的条件
     */
    public boolean executable() {
        return aics!=null && (aics.expectedInputGuard()!=null || aics.expectedOutputGuard()!=null
                || aics.expectedAnswerTypes()!=null && !aics.expectedAnswerTypes().isEmpty()
                || aics.expectedRouteActions()!=null) || gold!=null || !must.isEmpty() || !forbid.isEmpty() || criteria!=null && criteria.executable();
    }

    /**
     * 构造用于执行和判分的评测用例。
     *
     * <p>兼容未记录上下文的金标快照，缺省字段不参与序列化。</p>
     *
     * @param question 发给 Agent 的问题
     * @param must 必须出现的文本
     * @param forbid 禁止出现的文本
     * @param gold 语义判分标准，可空
     */
    public CaseSpec(String question, List<String> must, List<String> forbid, GoldStandard gold) {
        this(question, must, forbid, gold, null);
    }

    /**
     * 创建只含文本规则的用例，不触发金标判分。
     *
     * @param question 发给 Agent 的问题
     * @param must 必须出现的文本
     * @param forbid 禁止出现的文本
     */
    public CaseSpec(String question, List<String> must, List<String> forbid) {
        this(question, must, forbid, null);
    }
}
