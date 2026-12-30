package com.ai.aqp.service.impl;

import com.ai.aqp.security.Member;
import com.ai.aqp.controller.WorkbenchController.*;
import com.ai.aqp.dto.ReviewPolicy;
import com.ai.aqp.service.QualityService;
import com.ai.aqp.repository.QualityRepository;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ai.aqp.exception.EvaluationException.*;

/**
 * 为工作台汇总评测进展和审计记录，处理工单转交、人工质检及实验观察。
 *
 * <p>统一首页、人工复核与业务观察。复用已有判分和策略服务，禁止用界面汇总值决定发布。</p>
 */
@Service
@RequiredArgsConstructor
public class WorkbenchService {
    private final JdbcTemplate db;
    private final DuelService duels;
    private final QualityService quality;
    private final QualityRepository policies;

    /**
     * 汇总最近 7 个两侧均完成的对比实验，以及最近 50 个批次的试次进度和结论计数。
     *
     * @return 工作台首页数据
     */
    public Map<String,Object> overview() {
        var trends = db.queryForList("""
                SELECT d.duel_id FROM aqp_duel d JOIN aqp_run a ON a.run_id=d.base_run
                JOIN aqp_run b ON b.run_id=d.next_run WHERE a.status='DONE' AND b.status='DONE'
                ORDER BY d.created_at DESC,d.duel_id LIMIT 7
                """,String.class).stream().map(id -> {
            var pair = duels.analyze(UUID.fromString(id));
            return Map.of("job",pair.job(),"summary",pair.summary(),
                    "base",pair.baseline().label(),"next",pair.candidate().label());
        }).toList();
        // 有结果即计为已完成，包含 UNKNOWN。通过、失败和执行错误分列统计，三者相加未必等于已完成数。
        var recent = db.queryForList("""
                SELECT r.run_id AS id,COUNT(*) AS total,SUM(t.result IS NOT NULL) AS finished,
                SUM(IF(t.result->>'$.verdict'='PASS',1,0)) AS passed,
                SUM(IF(t.result->>'$.verdict'='FAIL',1,0)) AS failures,
                SUM(IF(t.result->>'$.verdict'='ERROR',1,0)) AS errors
                FROM (SELECT run_id,created_at FROM aqp_run ORDER BY created_at DESC,run_id LIMIT 50) r
                JOIN aqp_trial t ON r.run_id=t.run_id GROUP BY r.run_id,r.created_at ORDER BY r.created_at DESC
                """);
        return Map.of("trend",trends,"batches",recent);
    }

    /**
     * 按来源和待办状态分页。先筛选再分页，避免积压的待审或复核申请从队列消失。
     * @param page 页码，从零开始
     * @param kind 来源，可空串
     * @param state 状态，可空串
     *
     * @return 人工质检记录，event_ms 是原回答所属批次或采集记录的创建时间（毫秒），reviewed 是人工判定时间
     */
    public List<Map<String,Object>> inspections(int page,String kind,String state) {
        if(page<0 || page>1000000 || !Set.of("","ONLINE","HANDOFF","TRIAL").contains(kind)
                || !Set.of("","todo","done","conflict").contains(state)) throw invalid("质检筛选条件无效");
        return db.queryForList("""
            SELECT q.*,CAST(UNIX_TIMESTAMP(q.stamp)*1000 AS UNSIGNED) AS event_ms,i.decision,i.reason,i.actor,i.problem,a.action,a.assignee,
            (SELECT decision FROM aqp_inspection_action WHERE kind=q.kind AND source_id=q.id AND action='REVIEW' ORDER BY id DESC LIMIT 1) AS corrected,
            UNIX_TIMESTAMP(i.created_at)*1000 AS reviewed
            FROM (
              (SELECT 'TRIAL' AS kind,trial_id AS id,run_id AS batch,created_at AS stamp,
                spec->>'$.spec.question' AS question,result->>'$.answer' AS answer,result->>'$.verdict' AS machine,result->>'$.review.evidence' AS evidence
                FROM (SELECT t.*,r.created_at FROM aqp_trial t JOIN aqp_run r ON t.run_id=r.run_id
                WHERE t.result IS NOT NULL AND COALESCE(t.result->>'$.answer','') NOT IN ('','null')
                ) tr)
              UNION ALL
              (SELECT 'ONLINE', turn_id,NULL,created_at,payload->>'$.question',payload->>'$.answer',status,payload->>'$.evidence'
                FROM aqp_sample WHERE status<>'METRIC' AND payload->>'$.sampled'='true'
                )
              UNION ALL
              (SELECT 'HANDOFF',handoff_id,alias_code,created_at,question,answer,NULL,NULL
                FROM aqp_handoff)
            ) q LEFT JOIN aqp_inspection i ON i.source_id=q.id AND i.kind=q.kind
            LEFT JOIN aqp_inspection_action a ON a.id=(SELECT MAX(h.id) FROM aqp_inspection_action h WHERE h.kind=q.kind AND h.source_id=q.id)
            WHERE (?='' OR q.kind=?)
            HAVING (?='' OR (?='todo' AND (i.decision IS NULL OR a.action='REQUEST'))
                OR (?='done' AND i.decision IS NOT NULL AND COALESCE(a.action,'')<>'REQUEST')
                OR (?='conflict' AND machine IN ('PASS','FAIL') AND machine<>COALESCE(corrected,i.decision)))
            ORDER BY IF(a.action='REQUEST',1,0) DESC,i.decision IS NULL DESC,q.stamp DESC,q.kind,q.id LIMIT 26 OFFSET ?
            """,kind,kind,state,state,state,state,page*25);
    }

    /** 仅拦截常见格式，无法代替提交人核对工单别名、姓名和详细地址。 */
    private static final java.util.regex.Pattern CONTACT=java.util.regex.Pattern.compile(
        "(?<![0-9])(?:1[3-9][0-9](?:[ -]?[0-9]){8}|[1-9][0-9]{16}[0-9Xx])(?![0-9])|[\\w.+-]++@[\\w.-]+\\.[a-zA-Z]{2,}");

    /**
     * 登记评测员提供的接管别名和问答。提交前需要人工脱敏，发现常见联系方式和证件号直接拒收，以免更改原始证据。
     *
     * @param form 转交质检的工单内容
     * @param member 执行操作的认证账号
     * @throws com.ai.aqp.exception.EvaluationException 无编辑权、发现敏感信息或接管别名已经登记时
     */
    public void handoff(Handoff form,Member member) {
        String actor=member.name();
        if (!member.editor()) throw invalid("仅评测员可录入");
        if (CONTACT.matcher(form.alias()+"\n"+form.question()+"\n"+form.answer()).find())
            throw invalid("疑似包含手机号、身份证号或邮箱，请脱敏后再提交");
        try {
            db.update("INSERT INTO aqp_handoff(handoff_id,alias_code,question,answer,actor) VALUES(?,?,?,?,?)",
                    UUID.randomUUID().toString(),form.alias().strip(),form.question().strip(),form.answer().strip(),actor);
        } catch (DuplicateKeyException e) { throw conflict("此接管别名已经录入"); }
    }

    /**
     * 保存审核员对指定来源的人工判定。
     *
     * <p>来源白名单和条件插入共同拒绝伪造编号、纯指标曝光和未答复的试次。</p>
     *
     * @param form 人工质检提交内容
     * @param member 执行操作的认证账号
     * @throws com.ai.aqp.exception.EvaluationException 操作者不是审核员、质检来源无效或该记录已经质检时
     */
    @Transactional
    public void inspect(Inspection form,Member member) {
        String actor=member.name();
        if (!member.reviewer()) throw invalid("仅审核员可提交独立质检");
        if(form.problem()==null)throw invalid("请选择问题类型");
        String source=lockSource(form.kind(),form.source().toString());
        String assigned=db.query("SELECT assignee FROM aqp_inspection_action WHERE kind=? AND source_id=? AND action='ASSIGN' ORDER BY id DESC LIMIT 1",
                (rs,n)->rs.getString(1),form.kind(),form.source().toString()).stream().findFirst().orElse(null);
        if(assigned!=null && !assigned.equals(actor)) throw conflict("本条已指派给其他审核员");
        if ("HANDOFF".equals(form.kind()) && db.queryForObject(
                "SELECT COUNT(*) FROM aqp_handoff WHERE handoff_id=? AND actor=?",Integer.class,
                form.source().toString(),actor)>0) throw conflict("不得质检本人录入的接管内容");
        try {
            if (db.update("INSERT INTO aqp_inspection(kind,source_id,decision,reason,actor,problem) SELECT ?,?,?,?,?,? FROM "+source,
                    form.kind(),form.source().toString(),form.decision(),form.reason().strip(),actor,form.problem(),form.source().toString())!=1)
                throw missing();
        } catch (DuplicateKeyException e) { throw conflict("本条已质检，请刷新查看"); }
    }

    /**
     * 登记业务观察实验。
     *
     * <p>从现有策略派生实际分流，登记失败时回滚策略，防止无观察计划的意外分流。</p>
     *
     * @param form 业务观察实验的登记请求
     * @param member 执行操作的认证账号
     * @return 实验绑定的质检策略
     * @throws com.ai.aqp.exception.EvaluationException 操作者并非评测员、未启用分流、已有实验在运行，或抽样比例与基线任一发生变化时
     */
    @Transactional
    public ReviewPolicy experiment(Experiment form,Member member) {
        String actor=member.name();
        if (!member.editor() || !form.policy().enabled()) throw invalid("请由评测员配置 A/B 分流");
        var current=policies.current();
        var input=form.policy();
        if (current.enabled() || current.sample()!=input.sample() || !Objects.equals(current.baseline(),input.baseline()))
            throw conflict("请先停止当前实验，保持抽样和默认参数不变");
        // 仅当当前策略已关闭分流时才能启动新实验。抽样比例和基线都要保持原值，避免其他变化干扰组间比较。
        long end=System.currentTimeMillis()+form.days()*86400000L;
        if(input.expiresAt()!=null) end=Math.min(end,input.expiresAt());
        var next=quality.change(new ReviewPolicy(input.version(),0,true,input.ratio(),input.salt(),input.a(),input.b(),input.baseline(),end));
        db.update("INSERT INTO aqp_experiment(version,title,metric,minimum,days,hypothesis,actor,deadline_ms) VALUES(?,?,?,?,?,?,?,?)",
                next.version(),form.title().strip(),form.metric(),form.minimum(),form.days(),form.hypothesis().strip(),actor,end);
        return next;
    }

    /**
     * 查询指定版本的实验进展和反馈指标。
     *
     * <p>观察窗以源端发生时间为准。区分按策略分配的轮次、真实检索轮次和有效反馈，不推断未反馈。</p>
     *
     * @param requested 指定的策略版本，省略时读取当前版本
     * @return 指定版本的实验进展和反馈指标
     */
    @Transactional(readOnly=true)
    public Map<String,Object> experiments(Long requested) {
        var current=policies.current();
        long version=requested==null?current.version():requested;
        var history=db.queryForList("""
            SELECT p.version,p.config->>'$.enabled' AS active,e.title,e.metric,e.minimum,e.days,e.hypothesis,e.actor,
            UNIX_TIMESTAMP(p.created_at)*1000 AS started,COALESCE(e.deadline_ms,NULLIF(p.config->>'$.expiresAt','null')+0,
            UNIX_TIMESTAMP(TIMESTAMPADD(DAY,e.days,p.created_at))*1000) AS deadline
            FROM aqp_policy p LEFT JOIN aqp_experiment e ON e.version=p.version ORDER BY p.version DESC LIMIT 100
            """);
        // 断线补传按原始发生时间纳入观察窗，旧数据回退到接收时间。
        var arms=db.queryForList("""
            SELECT s.arm,COUNT(DISTINCT s.owner_tag) AS users,COUNT(*) AS turns,SUM(s.retrieved) AS exposures,COUNT(s.rating) AS ratings,
            ROUND(AVG(s.rating),2) AS csat,SUM(s.rating<=2) AS bad,COUNT(s.resolved) AS replies,SUM(s.resolved) AS solved,
            ROUND(AVG(s.elapsed)) AS latency FROM aqp_sample s LEFT JOIN aqp_experiment e ON s.version=e.version
            WHERE s.version=? AND s.arm IN ('A','B') AND (e.version IS NULL OR
              COALESCE(s.occurred_ms,UNIX_TIMESTAMP(s.created_at)*1000)<COALESCE(e.deadline_ms,UNIX_TIMESTAMP(TIMESTAMPADD(DAY,e.days,e.created_at))*1000))
            GROUP BY s.arm ORDER BY s.arm
            """,version);
        return Map.of("current",current,"history",history,"arms",arms);
    }

    /**
     * 列出工作台操作审计记录。
     *
     * <p>限定事件字段并按时间归并，历史表未记录的身份返回空值，不冒用当前查看人的身份。</p>
     *
     * @return 工作台操作审计记录，event_ms 与报告使用相同的数据库时间戳（毫秒），stamp 保留给旧客户端
     */
    public List<Map<String,Object>> audit() {
        return db.queryForList("""
            SELECT events.*,CAST(UNIX_TIMESTAMP(events.stamp)*1000 AS UNSIGNED) AS event_ms FROM (
              SELECT created_at AS stamp,'题目审核' AS kind,case_id AS source,actor,state AS action FROM aqp_decision
              UNION ALL SELECT created_at,'版本冻结',version_id,actor,label FROM aqp_target_version
              UNION ALL SELECT created_at,'报告复核',run_id,actor,decision FROM aqp_report_review
              UNION ALL SELECT created_at,'评测批次',run_id,created_by,status FROM aqp_run
              UNION ALL SELECT created_at,'题目替换',case_id,actor,CONCAT(old_rev,' → ',new_rev) FROM aqp_replacement
              UNION ALL SELECT created_at,'双版本评测',duel_id,actor,title FROM aqp_duel
              UNION ALL SELECT created_at,'策略版本',CAST(version AS CHAR),NULL,IF(config->>'$.enabled'='true','开启分流','默认检索') FROM aqp_policy
              UNION ALL SELECT created_at,'人工质检',source_id,actor,decision FROM aqp_inspection
              UNION ALL SELECT created_at,'接管录入',handoff_id,actor,'已录入' FROM aqp_handoff
              UNION ALL SELECT created_at,'业务实验',CAST(version AS CHAR),actor,title FROM aqp_experiment
            ) events ORDER BY stamp DESC,source DESC LIMIT 500
            """);
    }
    /** 对原始记录加锁，串行处理首判与后续动作。
     * @param kind 来源类型
     * @param id 原始编号
     * @return 已核验的白名单查询片段
     */
    private String lockSource(String kind,String id){
        String source=switch (kind) {
            case "HANDOFF" -> "aqp_handoff WHERE handoff_id=?";
            case "TRIAL" -> "aqp_trial WHERE trial_id=? AND COALESCE(result->>'$.answer','') NOT IN ('','null')";
            case "ONLINE" -> "aqp_sample WHERE turn_id=? AND status<>'METRIC' AND payload->>'$.sampled'='true'";
            default -> throw invalid("质检来源无效");
        };
        if(db.queryForList("SELECT 1 FROM "+source+" FOR UPDATE",id).isEmpty()) throw missing();
        return source;
    }

    /** 查询项目内当前可用的独立审核人员。
     * @param actor 当前项目身份
     * @return 可指派登录名
     */
    private List<String> reviewers(Member actor){
        return db.query("""
            SELECT u.username FROM aqp_user u JOIN aqp_project_member m ON m.user_id=u.id JOIN aqp_project p ON p.id=m.project_id
            WHERE u.enabled=1 AND m.role_code='reviewer' AND p.project_key=? ORDER BY u.username
            """,(rs,n)->rs.getString(1),actor.project());
    }

    /** 读取完整追加记录，只有编辑者可以读取指派候选。
     * @param kind 来源类别
     * @param id 来源编号
     * @param actor 请求者
     * @return 历史及可选人员
     */
    public Map<String,Object> actions(String kind,String id,Member actor){
        return Map.of("reviewers",actor.editor()?reviewers(actor):List.of(),"entries",db.queryForList("""
            SELECT action,assignee,actor,reason,decision,problem,created_at,
                   CAST(UNIX_TIMESTAMP(created_at)*1000 AS UNSIGNED) AS event_ms FROM aqp_inspection_action
            WHERE kind=? AND source_id=? ORDER BY id
            """,kind,id));
    }

    /** 校验指派归属和复核独立性，追加操作，不改机器评分和原人工意见。
     * @param f 操作内容
     * @param member 当前项目身份
     * @throws com.ai.aqp.exception.EvaluationException 无权限、状态已改变或来源无效
     */
    @Transactional
    public void act(InspectionAction f,Member member){
        String id=f.source().toString(),who=member.name();
        lockSource(f.kind(),id);
        String first=db.query("SELECT actor FROM aqp_inspection WHERE kind=? AND source_id=?",
            (rs,n)->rs.getString(1),f.kind(),id).stream().findFirst().orElse(null);
        var last=db.queryForList("SELECT action,actor FROM aqp_inspection_action WHERE kind=? AND source_id=? ORDER BY id DESC LIMIT 1",f.kind(),id);
        boolean pending=!last.isEmpty() && "REQUEST".equals(last.getFirst().get("action"));
        String assignee=null,problem=null,decision=null;
        switch(f.action()){
            case "ASSIGN" -> {
                if(first!=null || !member.editor() || f.assignee()==null || !reviewers(member).contains(f.assignee()))
                    throw invalid("只能将待质检记录指派给有效审核员");
                assignee=f.assignee();
            }
            case "REQUEST" -> {
                if(first==null || pending || !(member.editor() || member.reviewer())) throw conflict("请核对首判与复核状态");
            }
            case "REVIEW" -> {
                if(!pending || !member.reviewer() || who.equals(first) || who.equals(last.getFirst().get("actor"))
                        || f.decision()==null || f.problem()==null) throw invalid("需由首判和申请人以外的审核员提交完整结论");
                if("HANDOFF".equals(f.kind()) && db.queryForObject("SELECT COUNT(*) FROM aqp_handoff WHERE handoff_id=? AND actor=?",Integer.class,id,who)>0)
                    throw conflict("不得复核本人录入的接管记录");
                problem=f.problem();
                decision=f.decision();
            }
            default -> throw invalid("无效操作");
        }
        db.update("INSERT INTO aqp_inspection_action(kind,source_id,action,assignee,problem,decision,reason,actor) VALUES(?,?,?,?,?,?,?,?)",
                f.kind(),id,f.action(),assignee,problem,decision,f.reason().strip(),who);
    }
}
