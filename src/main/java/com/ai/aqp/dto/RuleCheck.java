package com.ai.aqp.dto;

/** 单条文本判定，offset 是 UTF-16 下标，未命中时为 -1。 */
public record RuleCheck(String word, boolean required, boolean passed, int offset,String type,String role,String detail) {
    /** 兼容旧文本命中记录，offset 为原回答的字符位置。 */
    public RuleCheck(String word,boolean required,boolean passed,int offset) {
        this(word,required,passed,offset,"LITERAL",required?"MUST":"BAN","历史逐字匹配");
    }

}
