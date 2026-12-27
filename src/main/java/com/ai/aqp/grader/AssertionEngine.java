package com.ai.aqp.grader;

import com.ai.aqp.dto.*;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.*;
import static com.ai.aqp.exception.EvaluationException.invalid;

/** 声明式文本判据。所有偏移都指向原回答，标准化只用于比较，绝不改写原答。 */
public final class AssertionEngine {
    private static final String DIGITS="零一二三四五六七八九";
    private static final Pattern NEG=Pattern.compile("(并非|并不|不是|不再|不|非|没有|未|不得|无法|不可|禁止|超过|大于|小于|少于|多于|至少|最多|高于|低于|不足|约|[-+])$");
    /** 仅使用静态纯函数。 */
    private AssertionEngine() {}

    /** 区分纯参考项和能独立决定通过的断言。 */
    public record Result(List<RuleCheck> checks,boolean passed,boolean hasHard) {}

    /** 对用户正则施加全匹配过程的读取预算，超限停止，禁止回溯拖死执行线程。 */
    private static final class Guard implements CharSequence {
        final String input;
        int budget=400_000;
        /** 保存不可变原文。 */
        Guard(String input) {this.input=input;}
        /** 返回原始 UTF-16 长度。 */
        public int length(){return input.length();}
        /** 每次正则引擎访问字符都消耗预算。 */
        public char charAt(int i) {
            if (--budget<0) throw new IllegalStateException("正则超出执行预算");
            return input.charAt(i);
        }
        /** 只用于输出已经匹配的片段。 */
        public CharSequence subSequence(int start,int end){return input.subSequence(start,end);}
    }

    /** 入库前拒绝空范围、隐式工具参数及无法执行的表达式。 */
    public static void validate(CaseSpec spec) {
        var c=spec.criteria();
        if(c==null) return;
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

    /** 保留否定、不等式和单位，不做无依据的同义词替换。只转换单位前的短中文整数。 */
    private static String number(String token) {
        if(token.matches("[0-9.]+"))return token;
        token=token.replace('两','二');
        if(!token.matches("[一二三四五六七八九]?十[一二三四五六七八九]?|[零一二三四五六七八九]"))return token;
        int pos=token.indexOf('十');
        if(pos<0)return Integer.toString(DIGITS.indexOf(token));
        return Integer.toString((pos==0?1:DIGITS.indexOf(token.charAt(0)))*10+
                (token.length()==pos+1?0:DIGITS.indexOf(token.charAt(pos+1))));
    }

    /** 映射每个规范化字符到原回答位置，以便界面定位命中。 */
    private static final class Text {
        final String value;
        final List<Integer> positions=new ArrayList<>();
        /** 逐字处理全半角和空白，按完整数词转换，避免把一百六误认成六。 */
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
                for(int i=0;i<token.length();i++) positions.add(parts.start());
            }
            value=b.toString();
        }
    }

    /** 对正向断言，否定语境和部分数字命中都不能算满足；禁止项则保守拦截。 */
    private static boolean qualified(String s,int start,int end,boolean ban) {
        if(start>0 && Character.isDigit(s.charAt(start)) && "0123456789.零一二三四五六七八九十百千万亿".indexOf(s.charAt(start-1))>=0)return false;
        if(end<s.length() && Character.isDigit(s.charAt(end-1)) && Character.isDigit(s.charAt(end)))return false;
        if(ban)return true;
        String left=s.substring(Math.max(0,start-10),start);
        if(NEG.matcher(left).find())return false;
        return !Character.isDigit(s.charAt(start)) || !s.substring(end).startsWith("以上") && !s.substring(end).startsWith("以下");
    }

    /** 在原始分句内找语境，避免把复审间隔、重拨时限当成主问题的答案。
     *  语境可以在数字前后；相同语境内有相互冲突的值时仍保守拦截。
     */
    private static boolean scoped(String answer,int offset,String anchor) {
        if(anchor==null)return true;
        String separators="。！？；，,;!?\r\n";
        int left=offset,right=offset;
        while(left>0 && separators.indexOf(answer.charAt(left-1))<0)left--;
        while(right<answer.length() && separators.indexOf(answer.charAt(right))<0)right++;
        return answer.substring(left,right).replace("*","").contains(anchor);
    }

    /** 返回原文位置，数值规则在有多个冲突数值时保守判为不满足。 */
    private static int locate(Criteria.Rule rule,String answer,Text text) {
        String expr=rule.value();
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
            if(!valid && !ban)return -1;
            if(valid) hit=text.positions.get(m.start());
        }
        return hit;
    }

    /** ANY 只组合正向必选项，所有禁用项独立生效，参考项仅保留判定证据。 */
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
            boolean ok=at!=-2 && ((at>=0)!=ban);
            if(ban) {bans++;valid&=ok;}
            if("MUST".equals(rule.role())) {n++;if(ok)matched++;}
            checks.add(new RuleCheck(rule.value(),!ban,ok,Math.max(-1,at),rule.type(),rule.role(),
                    detail+(at>=0?"命中原答第 "+(at+1)+" 字符":"未匹配或上下文冲突")));
        }
        return new Result(checks,valid && (n==0 || ("ALL".equals(criteria.mode())?matched==n:matched>0)),n+bans>0);
    }
}
