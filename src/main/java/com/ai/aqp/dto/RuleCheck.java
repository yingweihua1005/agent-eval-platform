package com.ai.aqp.dto;

/**
 * 单条文本规则的检查结果。
 *
 * <p>单条文本判定，offset 是 UTF-16 下标，未命中时为 -1。</p>
 *
 * @param word 目标文本
 * @param required 是否为正向匹配。MUST 和 BONUS 均为 true，是否影响硬性结论由 role 决定
 * @param passed 本项是否通过
 * @param offset 匹配器选择的原文 UTF-16 下标。未匹配或正则预算耗尽时为 -1，原因见 detail
 * @param type 匹配类型
 * @param role 规则角色
 * @param detail 判定详情
 */
public record RuleCheck(String word, boolean required, boolean passed, int offset,String type,String role,String detail) {
    /**
     * 构造单条文本规则的检查结果。
     *
     * <p>兼容旧文本命中记录，offset 为原回答的字符位置。</p>
     *
     * @param word 目标文本
     * @param required 是否为必须项
     * @param passed 本项是否通过
     * @param offset 首次命中的字符位置，未命中为负一
     */
    public RuleCheck(String word,boolean required,boolean passed,int offset) {
        this(word,required,passed,offset,"LITERAL",required?"MUST":"BAN","历史逐字匹配");
    }

}
