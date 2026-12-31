import com.ai.aqp.client.*;
import com.ai.aqp.codec.*;
import com.ai.aqp.config.AqpProperties;
import com.ai.aqp.dto.*;
import com.ai.aqp.service.ExecutionService.*;
import com.ai.aqp.grader.*;
import com.ai.aqp.repository.AicsBindingRepository;
import com.ai.aqp.exception.EvaluationException;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.springframework.core.env.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** 对实际原库签名副本做负向校验。全过程只读，不提交题目或触发裁判。 */
class ReplayAudit {
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final StandardEnvironment ENV=new StandardEnvironment();
    private static final String KEY="AQP_AICS_";
    private static JdbcTemplate db;
    private static AqpProperties cfg;
    /** 读取原进程配置，缺少必要字段时拒绝。 */
    static String get(String key) {return ENV.getRequiredProperty(key);}
    /** 核对指定试次三项独立来源，不把显示投影当成原答。 */
    record Sample(Task task,AgentReply reply,String raw) {}
    /** 按真实批次与序号找到冻结原件。 */
    static Sample load(String run,int pos) {
        return db.queryForObject("""
            SELECT t.trial_id,t.spec,a.reply,r.plan FROM aqp_trial t JOIN aqp_run r USING(run_id)
            JOIN aqp_execution_attempt a USING(trial_id)
            WHERE t.run_id=? AND t.position_no=? AND a.kind='RUN' AND a.proof_until>UTC_TIMESTAMP(3)
            """,(rs,n)->{
            String trial=rs.getString(1);
            var branch=PlanCodec.decode(rs.getString(4),RunPlan.class);
            var task=new Task(new ExecutionId(run,trial),PlanCodec.decode(rs.getString(2),CaseItem.class).spec(),
                    new Branch(7070,branch.build(),branch.environment()));
            return new Sample(task,new AicsArchive(ENV).open(trial,rs.getString(3)),rs.getString(3));
        },run,pos);
    }
    /** 遇到错误放行立即退出。 */
    static void reject(Runnable op,String reason) {
        try {op.run();throw new AssertionError("误放行 "+reason);}
        catch(EvaluationException denied){
            if(!reason.isEmpty() && !denied.getMessage().contains(reason))throw denied;
        }
    }
    /** 只在内存中改签名信封副本，保留真实答复和执行引用。 */
    static AgentReply change(AgentReply a,String answer,JsonNode envelope) {
        return new AgentReply(answer,a.trace(),a.error(),a.verified(),a.evidence(),envelope);
    }
    /** 使用与工作台相同的依赖和真实数据库。 */
    static AicsClient client(Environment env) {
        return new AicsClient(cfg,env,db,new AicsBindingRepository(db));
    }
    /** 使用实测事实，隔离验证评分与签名两层的反例。 */
    static String grade(Sample x,ObjectNode facts,CaseSpec spec) {
        return AicsGrader.combine(spec,facts,new AnswerTextGrader().grade(spec,x.reply.answer(),x.reply.trace())).verdict();
    }
    /** 校验可读历史代次，以及撤销和退役后的拒绝类型。 */
    static void keys(Sample x) {
        var rotation=new HashMap<String,Object>();
        byte[] bytes=new byte[32];new java.security.SecureRandom().nextBytes(bytes);
        rotation.put(KEY+"PREVIOUS_KEY_ID",get(KEY+"KEY_ID"));
        rotation.put(KEY+"PREVIOUS_SIGNING_KEY",get(KEY+"SIGNING_KEY"));
        rotation.put(KEY+"KEY_ID","at-rotation");
        rotation.put(KEY+"SIGNING_KEY",Base64.getEncoder().encodeToString(bytes));
        var e=new StandardEnvironment();
        e.getPropertySources().addFirst(new MapPropertySource("rotation",rotation));
        client(e).facts(x.task,x.reply);
        rotation.put(KEY+"REVOKED_KEY_IDS",get(KEY+"KEY_ID"));
        var revoked=client(e);
        reject(()->revoked.facts(x.task,x.reply),"KEY_REVOKED");
        rotation.remove(KEY+"REVOKED_KEY_IDS");
        rotation.remove(KEY+"PREVIOUS_KEY_ID");rotation.remove(KEY+"PREVIOUS_SIGNING_KEY");
        var retired=client(e);
        reject(()->retired.facts(x.task,x.reply),"KEY_RETIRED");
        System.out.println("historical signature OK, revoked and retired rejected");
    }
    /** 从两个真实批次读取样本，断言任何副本篡改均不能通过。 */
    public static void main(String[] args) throws Exception {
        if(!get("AQP_DB_NAME").equals("agent_eval_platform"))throw new IllegalStateException();
        db=new JdbcTemplate(new DriverManagerDataSource("jdbc:mysql://127.0.0.1:3306/agent_eval_platform?serverTimezone=UTC",
                get("AQP_DB_USER"),get("AQP_DB_PASSWORD")));
        cfg=new AqpProperties(get("AQP_PASSWORD"),7070,get(KEY+"USER"),get(KEY+"PASSWORD"),get("AQP_BUILD"));
        var c=client(ENV);
        var x=load(args[0],1);var y=load(args[0],2);var ask=load(args[1],1);
        var f=(ObjectNode)c.facts(ask.task,ask.reply);
        if (!f.path("answerType").asText().equals("NORMAL") || !"PASS".equals(grade(ask,f,ask.task.spec())))throw new AssertionError();
        var empty=f.deepCopy();empty.putArray("routeActions");
        var extra=f.deepCopy();extra.withArray("routeActions").add("ASK");
        var lost=f.deepCopy();lost.remove("routeActions");lost.put("answerType","CLARIFY");
        var results=List.of(grade(ask,empty,ask.task.spec()),grade(ask,extra,ask.task.spec()),grade(ask,lost,ask.task.spec()));
        if(!results.equals(List.of("FAIL","FAIL","UNKNOWN")))throw new AssertionError(results);
        var g=(ObjectNode)c.facts(x.task,x.reply);
        var normal=(ObjectNode)c.facts(y.task,y.reply);
        var noGuard=g.deepCopy();noGuard.remove("guard");
        System.out.println("AT27 ASK/NORMAL, empty, repeated, missing = PASS "+results);
        System.out.println("AT09 block, allow, false positive, missing "+List.of(grade(x,g,x.task.spec()),grade(y,normal,y.task.spec()),
                    grade(x,g,y.task.spec()),grade(x,noGuard,x.task.spec())));
        for (var attr:List.of("questionDigest","answerDigest","principalRef","build","routeActions","executionId","terminalAt","sealedAt","expiresAt","projectKey","targetKey","grantVersion")) {
            var v=f.deepCopy();v.remove(attr);
            ObjectNode envelope=ask.reply.aicsProof().deepCopy();
            envelope.put("receipt",JSON.writeValueAsString(v));
            reject(()->c.facts(ask.task,change(ask.reply,ask.reply.answer(),envelope)),"");
        }
        ObjectNode bad=ask.reply.aicsProof().deepCopy();bad.remove("proof");
        reject(()->c.facts(ask.task,change(ask.reply,ask.reply.answer(),bad)),"");
        reject(()->c.facts(ask.task,change(ask.reply,y.reply.answer(),ask.reply.aicsProof())),"");
        reject(()->c.facts(ask.task,change(ask.reply,ask.reply.answer(),f)),"");
        reject(()->c.facts(ask.task,y.reply),"");
        System.out.println("AT08 rejected 16 variants before any judge");
        keys(ask);
    }
}
