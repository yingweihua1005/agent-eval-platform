package com.ai.aqp.controller;

import com.ai.aqp.runner.QualityWorker;
import com.ai.aqp.security.ProjectAccess;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static com.ai.aqp.exception.EvaluationException.conflict;

/** 工作台读取实际执行进度和用量，管理员设置额度并登记外部请求核账结论。 */
@RestController
@RequestMapping("/aqp/v1")
@RequiredArgsConstructor
public class ExecutionController {
    private final JdbcTemplate db;
    private final QualityWorker quality;
    private final ProjectAccess audit;

    /** 只投影运行元数据；领取凭证、原答、知识证据不进入监控列表。 */
    private static final String DETAILS="""
        SELECT a.id,a.kind,a.intent_key,a.trial_id,a.turn_id,t.run_id,a.stage,a.problem,a.reason,
            a.agent_at,a.judge_at,a.started_at,a.finished_at,a.checked_by,a.check_note
        FROM aqp_execution_attempt a LEFT JOIN aqp_trial t USING(trial_id)
        """;

    /**
     * 按数据库自然日汇总已登记的调用和有实际账单的用量，未上报保留空值。
     * @return 队列、异常、最近裁判、项目限额和质检同步时间
     */
    @GetMapping("/execution")
    public Map<String,Object> monitor(){
        return Map.of("limits",db.queryForMap("SELECT daily_agent,daily_judge,batch_limit,revision FROM aqp_project"),
            "usage",db.queryForMap("""
                SELECT CURRENT_DATE AS day,
                    COUNT(IF(agent_at>=CURRENT_DATE,1,NULL)) AS agents,
                    COUNT(IF(judge_at>=CURRENT_DATE,1,NULL)) AS judges,
                    SUM(IF(agent_at>=CURRENT_DATE,agent_tokens,NULL)) AS agent_tokens,
                    SUM(IF(judge_at>=CURRENT_DATE,judge_tokens,NULL)) AS judge_tokens,
                    COUNT(IF(agent_at>=CURRENT_DATE AND agent_tokens IS NULL,1,NULL)) AS missing_agent,
                    COUNT(IF(judge_at>=CURRENT_DATE AND judge_tokens IS NULL,1,NULL)) AS missing_judge
                FROM aqp_execution_attempt WHERE agent_at>=CURRENT_DATE OR judge_at>=CURRENT_DATE
                """),
            "queue",db.queryForMap("""
                SELECT (SELECT COUNT(*) FROM aqp_trial WHERE status='QUEUED') AS waiting,
                  (SELECT COUNT(*) FROM aqp_trial WHERE status='RUNNING') AS running,
                  (SELECT COUNT(*) FROM aqp_sample WHERE status='QUEUED') AS samples,
                  (SELECT COUNT(*) FROM aqp_sample WHERE status='ERROR') AS sample_errors,
                  COUNT(IF(stage IN ('ANSWERED','JUDGING'),1,NULL)) AS grading,
                  COUNT(IF(stage='FAILED',1,NULL)) AS failed,
                  COUNT(IF(stage='VERIFY' AND checked_by IS NULL,1,NULL)) AS pending
                FROM aqp_execution_attempt
                """),
            "latest",db.queryForList(DETAILS+" WHERE a.judge_at IS NOT NULL ORDER BY a.judge_at DESC LIMIT 1"),
            "problems",db.queryForList(DETAILS+"""
                WHERE a.problem IS NOT NULL
                ORDER BY (a.stage='VERIFY' AND a.checked_by IS NULL) DESC,a.id DESC LIMIT 100
                """),"synced",quality.lastSync(),"sync",quality.health());
    }

    /**
     * 提供批次各试次和每次重判的实际执行记录，不改变原报告摘要。
     * @param run 批次编号
     * @return 按尝试顺序排列的明细，旧版批次可能为空
     */
    @GetMapping("/execution/{run}")
    public List<Map<String,Object>> attempts(@PathVariable UUID run){
        return db.queryForList(DETAILS+" WHERE t.run_id=? ORDER BY a.id",run.toString());
    }

    /**
     * 管理员编辑项目预算，日限额为零表示暂停。
     * @param agent 每日问答次数
     * @param judge 每日裁判次数
     * @param batch 单任务试次上限
     * @param revision 已读取的项目版本
     */
    public record Limits(@NotNull @Min(0) @Max(1000000) Integer agent,@NotNull @Min(0) @Max(1000000) Integer judge,
                         @Min(1) @Max(2500) int batch,@Min(1) long revision){}

    /**
     * 将限额和审计一起保存，当前已登记的请求继续执行。
     * @param form 项目配置
     * @param actor 实际管理员
     * @throws com.ai.aqp.exception.EvaluationException 编辑版本已经变化
     */
    @Transactional
    @PostMapping("/management/limits")
    public void limits(@Valid @RequestBody Limits form,@RequestAttribute("aqp.actor") String actor){
        if(db.update("""
            UPDATE aqp_project SET daily_agent=?,daily_judge=?,batch_limit=?,revision=revision+1 WHERE revision=?
            """,form.agent(),form.judge(),form.batch(),form.revision())!=1)throw conflict("配置已更新，请刷新");
        audit.log(actor,"调整执行额度","project",200,"问答 "+form.agent()+"，裁判 "+form.judge()+"，单任务 "+form.batch());
    }

    /**
     * 外部核账记录。
     * @param note 核实依据及结论，不含问答或凭据
     */
    public record Check(@NotBlank @Size(min=5,max=300) String note){}

    /**
     * 只记录人工核实结论并解除复测限制，不重发、不改原评分。
     * @param id 尝试编号
     * @param form 核实依据
     * @param actor 管理员账号
     * @throws com.ai.aqp.exception.EvaluationException 已经核实或未处于待核实状态
     */
    @Transactional
    @PostMapping("/management/attempts/{id}/check")
    public void check(@PathVariable long id,@Valid @RequestBody Check form,@RequestAttribute("aqp.actor") String actor){
        if(form.note().strip().length()<5)throw com.ai.aqp.exception.EvaluationException.invalid("请填写核账依据和结论");
        if(db.update("""
            UPDATE aqp_execution_attempt SET checked_by=?,check_note=?
            WHERE id=? AND stage='VERIFY' AND checked_by IS NULL
            """,actor,form.note().strip(),id)!=1)throw conflict("此调用已核实或状态发生变化");
        audit.log(actor,"核实外部调用",String.valueOf(id),200,"仅解除重试限制，保留原始评测结论");
    }
}
