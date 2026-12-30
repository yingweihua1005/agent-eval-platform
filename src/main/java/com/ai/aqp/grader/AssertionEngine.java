package com.ai.aqp.grader;

import com.ai.aqp.dto.*;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.*;
import static com.ai.aqp.exception.EvaluationException.invalid;

/**
 * 校验和执行文本断言，定位原始回答中的匹配区间并汇总判定。
 *
 * <p>声明式文本判据。所有偏移都指向原回答，标准化只用于比较，绝不改写原答。</p>
 */
public final class AssertionEngine {
    /** 中文数词与数字之间的换算表。 */
    private static final String DIGITS="零一二三四五六七八九";
    /** 用于识别否定语境的表达。 */
    private static final Pattern NEG=Pattern.compile("(并非|并不|不是|不再|不|非|没有|未|不得|无法|不可|禁止|超过|大于|小于|少于|多于|至少|最多|高于|低于|不足|约|[-+])$");
    /** 限制实例化，统一通过静态入口校验配置和执行文本断言。 */
    private AssertionEngine() {}

    /**
     * 一组文本断言的汇总结论。
     *
     * <p>区分纯参考项和能独立决定通过的断言。</p>
     *
     * @param checks 逐条检查结果
     * @param passed 组合规则是否通过
     * @param hasHard 是否包含硬性条件
     */
    public record Result(List<RuleCheck> checks,boolean passed,boolean hasHard) {}

    /**
     * 为正则匹配提供限制读取次数的字符序列。
     *
     * <p>对用户正则施加全匹配过程的读取预算，超限停止，禁止回溯拖死执行线程。</p>
     */
    private static final class Guard implements CharSequence {
        /** 用于匹配的原始字符序列。 */
        final String input;
        /** 正则匹配还允许读取字符的次数。 */
        int budget=400_000;
        /**
         * 创建按读取次数限制匹配开销的文本视图。
         *
         * <p>保存不可变原文。</p>
         *
         * @param input 要限制访问次数的原始字符序列
         */
        Guard(String input) {this.input=input;}
        /**
         * 读取受限字符序列的长度。
         *
         * <p>返回原始 UTF-16 长度。</p>
         *
         * @return 受限字符序列的长度
         */
        public int length(){return input.length();}
        /**
         * 在匹配预算内读取指定位置的字符。
         *
         * @param i 字符下标
         * @return 指定位置的字符
         */
        public char charAt(int i) {
            if (--budget<0) throw new IllegalStateException("正则超出执行预算");
            return input.charAt(i);
        }
        /**
         * 返回原文的指定子序列，读取预算只在当前视图的 charAt 中扣减。
         *
         * @param start 起始下标，包含该位置
         * @param end 结束下标，不包含该位置
         * @return 指定范围的字符序列
         */
        public CharSequence subSequence(int start,int end){return input.subSequence(start,end);}
    }

    /**
     * 校验文本断言配置及匹配表达式。
     *
     * <p>入库前拒绝空范围、隐式工具参数及无法执行的表达式。</p>
     *
     * @param spec 评测用例，包含问题、文本规则和可选的金标与结构化判据
     * @throws com.ai.aqp.exception.EvaluationException 工具与参数不匹配、标注缺失，或正则、数值范围及语境配置无效时
     */
    public static void validate(CaseSpec spec) {
        var c=spec.criteria();
        if(c==null) return;
        if(c.calls()!=null && c.tool()!=null)throw invalid("工具序列和单工具不可同时指定");
        if(c.parameters()!=null && (c.tool()==null || "NONE".equals(c.tool()))) throw invalid("参数需要指定工具");
        if(c.documents()!=null && c.documents().isEmpty() || c.k()!=null && c.documents()==null)
            throw invalid("请填写非空文档标注");
        if(c.intent()!=null && c.intent().isBlank() || c.outcome()!=null && c.outcome().isBlank())
            throw invalid("意图或终态不可为空串");
        for(var r:c.rules()) {
            if(r.anchor()!=null && (!"RANGE".equals(r.type()) || r.anchor().isBlank()))
                throw invalid("只有数值范围支持非空语境");
            if("REGEX".equals(r.type())) {
                if(r.value().matches("(?s).*\\\\[1-9].*") || r.value().contains("(") || r.value().contains(")"))
                    throw invalid("正则不支持分组或反向引用，请使用简单字符类和量词");
                try {
                    if(Pattern.compile(r.value()).matcher("").find()) throw invalid("正则不能匹配空串");
                } catch(PatternSyntaxException ex) {throw invalid("正则格式错误");}
            }
            if("NORMALIZED".equals(r.type()) && new Text(r.value()).value.isEmpty())throw invalid("标准化后内容为空");
            if("RANGE".equals(r.type())) {
                if(r.min()==null || r.max()==null || r.min().signum()<0 || r.min().compareTo(r.max())>0
                        || !r.value().matches("[\\p{L}%‰元/]{1,16}")) throw invalid("数值判据需非负上下界及单位");
            } else if(r.min()!=null || r.max()!=null) throw invalid("只有数值范围可填写上下界");
        }
    }

    /**
     * 将单位前的中文短整数转换为十进制文本。先把“两”换成“二”，再处理个位数和十位数，其他格式保留替换后的文本。
     *
     * @param token 待解析的数字文本
     * @return 用于比较的数字表示
     */
    private static String number(String token) {
        if(token.matches("[0-9.]+"))return token;
        token=token.replace('两','二');
        if(!token.matches("[一二三四五六七八九]?十[一二三四五六七八九]?|[零一二三四五六七八九]"))return token;
        int pos=token.indexOf('十');
        if(pos<0)return Integer.toString(DIGITS.indexOf(token));
        return Integer.toString((pos==0?1:DIGITS.indexOf(token.charAt(0)))*10+
                (token.length()==pos+1?0:DIGITS.indexOf(token.charAt(pos+1))));
    }

    /** 保存规范化回答及其字符到原文位置的映射。 */
    private static final class Text {
        /** 处理全半角、空白和数字后的匹配文本。 */
        final String value;
        /** 从规范化下标到原回答位置的对应表。 */
        final List<Integer> positions=new ArrayList<>();
        /**
         * 建立规范化文本与原回答之间的位置映射。
         *
         * <p>逐字处理全半角和空白，按完整数词转换，避免把一百六误认成六。</p>
         *
         * @param raw 尚未规范化的原始回答
         */
        Text(String raw) {
            var b=new StringBuilder();
            var parts=Pattern.compile("[零一二三四五六七八九两十百千万亿]+(?=\\s*(?:小时|分钟|年|天|月|秒|元|次|日))|.",Pattern.DOTALL).matcher(raw);
            while(parts.find()) {
                String token=Normalizer.normalize(parts.group(),Normalizer.Form.NFKC);
                if(token.isBlank() || token.equals("*"))continue;
                if(parts.end()<raw.length() && token.matches("[零一二三四五六七八九两十百千万亿]+")
                        && raw.substring(parts.end(),Math.min(raw.length(),parts.end()+10)).matches("(?s)\\s*(小时|分钟|年|天|月|秒|元|次|日).*"))
                    token=number(token);
                b.append(token);
                // 规范化后长度可能变化，同一段产生的字符都映射到该段原文的起点，供报告定位。
                for(int i=0;i<token.length();i++) positions.add(parts.start());
            }
            value=b.toString();
        }
    }

    /**
     * 检查规范化命中的数字边界。禁用项也检查边界，正向项另查左侧否定语和数字后的“以上”“以下”。
     *
     * @param s 待检查的回答文本
     * @param start 起始下标，包含该位置
     * @param end 结束下标，不包含该位置
     * @param ban 是否检查禁用项
     * @return 命中片段是否满足当前规则的上下文要求
     */
    private static boolean qualified(String s,int start,int end,boolean ban) {
        if(start>0 && Character.isDigit(s.charAt(start)) && "0123456789.零一二三四五六七八九十百千万亿".indexOf(s.charAt(start-1))>=0)return false;
        if(end<s.length() && Character.isDigit(s.charAt(end-1)) && Character.isDigit(s.charAt(end)))return false;
        if(ban)return true;
        String left=s.substring(Math.max(0,start-10),start);
        if(NEG.matcher(left).find())return false;
        return !Character.isDigit(s.charAt(start)) || !s.substring(end).startsWith("以上") && !s.substring(end).startsWith("以下");
    }

    /**
     * 未设置锚点时直接放行。否则在命中位置所在的原始分句中去掉星号，检查是否包含指定锚点。
     *
     * @param answer 本轮生成的回答正文
     * @param offset 原回答中的字符下标
     * @param anchor 待匹配的定位文本
     * @return 命中位置是否在指定锚点的作用范围内
     */
    private static boolean scoped(String answer,int offset,String anchor) {
        if(anchor==null)return true;
        String separators="。！？；，,;!?\r\n";
        int left=offset,right=offset;
        while(left>0 && separators.indexOf(answer.charAt(left-1))<0)left--;
        while(right<answer.length() && separators.indexOf(answer.charAt(right))<0)right++;
        return answer.substring(left,right).replace("*","").contains(anchor);
    }

    /**
     * 定位规则在回答原文中的命中位置，未命中时为负一。
     *
     * <p>返回原文位置，数值规则在有多个冲突数值时保守判为不满足。</p>
     *
     * @param rule 当前文本匹配规则
     * @param answer 本轮生成的回答正文
     * @param text 规范化文本及原文位置映射
     * @return 规则在回答原文中的命中位置，未命中时为负一
     */
    private static int locate(Criteria.Rule rule,String answer,Text text) {
        String expr=rule.value();
        // 整句和正则直接用原文匹配，只有规范化文本和范围匹配会继续检查上下文。
        if("EXACT".equals(rule.type()))return answer.strip().equals(expr.strip())?answer.indexOf(expr.strip()):-1;
        if("REGEX".equals(rule.type())) {
            Matcher m=Pattern.compile(expr).matcher(new Guard(answer));
            return m.find() && m.end()>m.start()?m.start():-1;
        }
        String term=new Text(expr).value;
        if(term.isEmpty())return -1;
        boolean range="RANGE".equals(rule.type()),ban="BAN".equals(rule.role());
        var m=Pattern.compile((range?"(?<![0-9.])([0-9]{1,16}(?:[.][0-9]{1,6})?)":"")+Pattern.quote(term)).matcher(text.value);
        int hit=-1;
        while(m.find()) {
            if(range && !scoped(answer,text.positions.get(m.start()),rule.anchor()))continue;
            boolean valid=qualified(text.value,m.start(),m.end(),ban);
            if(range) {
                var v=new BigDecimal(m.group(1));
                valid=valid && v.compareTo(rule.min())>=0 && v.compareTo(rule.max())<=0;
            }
            // 正向判据遇到上下文冲突就停止，避免从同一回答的多次提及中只挑有利的一处。
            if(!valid && !ban)return -1;
            // 保留最后一次有效匹配的原文位置。禁用项即使另有无效匹配，先前命中仍然生效。
            if(valid) hit=text.positions.get(m.start());
        }
        return hit;
    }

    /**
     * 执行用例的文本断言。
     *
     * <p>ANY 只组合正向必选项，所有禁用项独立生效，参考项仅保留判定证据。</p>
     *
     * @param criteria 要执行的文本判据
     * @param answer 本轮生成的回答正文
     * @return 逐项检查结果与组合判定
     */
    public static Result check(Criteria criteria,String answer) {
        var text=new Text(answer);
        var checks=new ArrayList<RuleCheck>();
        int n=0,matched=0,bans=0;
        boolean valid=true;
        for(var rule:criteria.rules()) {
            boolean ban="BAN".equals(rule.role());
            int at;
            String detail=rule.min()==null?"":rule.min()+"–"+rule.max()+" "+rule.value()+" · ";
            if(rule.anchor()!=null)detail+="语境「"+rule.anchor()+"」 · ";
            try {at=locate(rule,answer,text);}
            catch(IllegalStateException e) {at=-2;detail+="超出正则预算 · ";}
            // 正则超出预算记为 -2，连禁用项也不能据此判为安全。普通未匹配才按 -1 处理。
            boolean ok=at!=-2 && ((at>=0)!=ban);
            // BAN 全部通过是前提，ALL 和 ANY 只合并 MUST，BONUS 不进入硬性条件计数。
            if(ban) {bans++;valid&=ok;}
            if("MUST".equals(rule.role())) {n++;if(ok)matched++;}
            checks.add(new RuleCheck(rule.value(),!ban,ok,Math.max(-1,at),rule.type(),rule.role(),
                    detail+(at>=0?"命中原答第 "+(at+1)+" 字符":"未匹配或上下文冲突")));
        }
        return new Result(checks,valid && (n==0 || ("ALL".equals(criteria.mode())?matched==n:matched>0)),n+bans>0);
    }
}
