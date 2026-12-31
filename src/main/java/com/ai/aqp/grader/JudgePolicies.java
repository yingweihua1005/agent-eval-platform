package com.ai.aqp.grader;

import static com.ai.aqp.exception.EvaluationException.*;
import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.config.JudgeProperties;
import com.ai.aqp.repository.ProjectRepository;
import jakarta.validation.constraints.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 管理本项目裁判的不可变配置，地址与密钥仅由服务端注入。 */
@Service
@RequiredArgsConstructor
public class JudgePolicies {
    private final JdbcTemplate db;
    private final ProjectRepository project;
    private final JudgeProperties settings;
    @Value("${AQP_AGENT_PROTOCOL:agent-learning}") private String protocol;

    /** @return 当前部署对应的固定策略表名，禁止调用方指定表名 */
    private String policyTable() {
        return com.ai.aqp.codec.EvaluationWire.PROTOCOL.equals(protocol) ? "aqp_aics_judge_policy" : "aqp_judge_policy";
    }

    /** @return 当前协议的策略历史，旧版策略不参与客服判分 */
    public List<Map<String,Object>> history() {
        return db.queryForList("SELECT version,config,actor,created_at FROM "+policyTable()+" ORDER BY version DESC");
    }
    @Value("${AQP_JUDGE_SECONDS:40}") private int seconds;

    /** 每次评分使用同一版提示词和规则。配置版本也是提示词版本。
     * @param version 已读取的版本号
     * @param name 裁判名称
     * @param model 部署端实际模型名
     * @param prompt 完整系统提示词，不包含对话
     * @param dimensions 用于计算最低分的维度
     * @param pass 通过最低分
     * @param warn 盲评预警最低分
     * @param timeout 单次上限秒数
     * @param enabled 是否启用
     */
    public record Policy(@Min(0) long version,@NotBlank @Size(max=80) String name,@NotNull @Size(max=200) String model,
        @NotBlank @Size(max=8000) String prompt,@NotEmpty @Size(max=4) Set<@NotNull @Pattern(regexp="relevance|grounded|compliant|overall") String> dimensions,
        @Min(2) @Max(5) int pass,@Min(1) @Max(4) int warn,@Min(1) @Max(60) int timeout,boolean enabled){}

    /** 仅在首次升级创建默认快照。并发启动时使用先写入的版本。 */
    @jakarta.annotation.PostConstruct
    void initialize(){
        if(db.queryForObject("SELECT COUNT(*) FROM "+policyTable(),Integer.class)>0)return;
        if (com.ai.aqp.codec.EvaluationWire.PROTOCOL.equals(protocol)) {
            // 外发仍需单独批准地址。正文不外发，忠实度无依据，不能作为最低分维度。
            var first=new Policy(1,"客服单轮行为裁判",settings.model(),ModelJudge.PROMPT,
                    Set.of("relevance","compliant"),4,3,seconds,true);
            try { insert(first,"SYSTEM"); } catch (DuplicateKeyException exists) {
                if (history().isEmpty()) throw exists;
            }
            return;
        }
        var first=new Policy(1,"客服业务裁判",settings.model(),ModelJudge.PROMPT,
                Set.of("relevance","grounded","compliant","overall"),4,3,Math.clamp(seconds,1,60),settings.ready());
        try{insert(first,"SYSTEM");}catch(DuplicateKeyException ignored){ /* 另一实例已创建初始配置。 */ }
    }

    /** @return 最新配置，历史版本不自动迁移到新模型 */
    public Policy current(){
        return PlanCodec.decode(db.queryForObject("SELECT config FROM "+policyTable()+" ORDER BY version DESC LIMIT 1",
            String.class),Policy.class);
    }

    /** @return 当前版本与部署一致且允许发起付费调用 */
    public boolean ready(){
        var p=current();
        return p.enabled() && settings.ready() && settings.model().equals(p.model());
    }

    /** 校验与当前部署绑定的配置并追加版本。避免运行中的试次或重判切换判据。
     * @param p 编辑前的版本与新配置
     * @param actor 管理员账号
     * @return 已保存的版本
     */
    @Transactional
    public Policy publish(Policy p,String actor){
        // 离线提交锁住项目保护范围，线上领取和原答重判锁住额度行。按相同顺序取得两者后才检查空闲。
        project.lock();
        db.queryForObject("SELECT id FROM aqp_project FOR UPDATE",Long.class);
        if(p.version()!=current().version())throw conflict("裁判配置已变化，请刷新");
        if (com.ai.aqp.codec.EvaluationWire.PROTOCOL.equals(protocol)
                && !Set.of("relevance","compliant").containsAll(p.dimensions())) throw invalid("客服不外发知识正文，请仅选相关性与合规性");
        if(p.warn()>=p.pass())throw invalid("预警分数必须低于通过分数");
        if(!settings.model().equals(p.model()) || p.enabled() && !settings.ready())throw invalid("请选择部署端已配置的模型");
        for(String field:List.of("categoryOk","relevance","grounded","compliant","overall","required","prohibited","rationale","faith","cause","claims","correct"))
            if(!p.prompt().contains(field))throw invalid("提示词缺少评分字段 "+field);
        if(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM aqp_run WHERE status NOT IN ('DONE','CANCELLED'))
                    OR EXISTS(SELECT 1 FROM aqp_execution_attempt WHERE finished_at IS NULL)
                """,Boolean.class))throw conflict("有任务未结束，请在空闲时发布裁判配置");
        var next=new Policy(p.version()+1,p.name().strip(),p.model(),p.prompt(),p.dimensions(),p.pass(),p.warn(),p.timeout(),p.enabled());
        insert(next,actor);
        return next;
    }

    /** 只追加配置快照，历史判定可按版本还原。
     * @param p 发布内容
     * @param actor 发布人
     */
    private void insert(Policy p,String actor){
        db.update("INSERT INTO "+policyTable()+"(version,config,actor) VALUES(?,?,?)",p.version(),PlanCodec.encode(p),actor);
    }
}
