package com.ai.aqp.controller;

import static com.ai.aqp.exception.EvaluationException.*;
import com.ai.aqp.dto.Workflow.*;
import com.ai.aqp.repository.*;
import com.ai.aqp.security.Member;
import com.ai.aqp.service.impl.CollectionService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** 维护业务分类、批量变更修订和查询影响范围。所有写入经过项目编辑权限检查。 */
@RestController
@RequestMapping("/aqp/v1/workflow")
@RequiredArgsConstructor
public class CaseManagementController {
    private final JdbcTemplate db;
    private final ProjectRepository project;
    private final CollectionService collections;
    private final StandardRepository standards;

    /** 分类路径不改名，停用不影响已有报告。
     * @param name 项目内路径
     * @param enabled 是否开放新引用
     */
    public record Category(@NotBlank @Size(max=100) String name,boolean enabled){}

    /** 保存或切换业务分类状态。
     * @param form 分类及开关
     * @param member 当前编辑人
     */
    @PostMapping("/categories")
    public void category(@Valid @RequestBody Category form,@RequestAttribute("aqp.member") Member member){
        if("未分类".equals(form.name().strip()))throw invalid("未分类用于尚未分配分类的用例");
        db.update("INSERT INTO aqp_category(name,enabled,actor) VALUES(?,?,?) ON DUPLICATE KEY UPDATE enabled=?,actor=?",
            form.name().strip(),form.enabled(),member.name(),form.enabled(),member.name());
    }

    /** 一次针对明确的题号和修订号执行相同操作。
     * @param items 至多五百个不重复引用
     * @param action 送审、停用、恢复或入集
     * @param reason 送审依据或变更说明
     * @param target 加入的目标草稿与代次，其他操作为空
     */
    public record Batch(@NotEmpty @Size(max=500) List<@NotNull @Valid Ref> items,
            @NotNull @Pattern(regexp="SUBMIT|DISABLE|ENABLE|ADD") String action,
            @NotBlank @Size(max=512) String reason,@Valid Destination target){}

    /** 锁内核对最新修订，一项失败整批回滚，启用不会覆盖审核退回或失效。
     * @param batch 操作及精确修订
     * @param member 当前项目操作者
     * @throws com.ai.aqp.exception.EvaluationException 选中修订过时、审核状态或目标代次不匹配
     */
    @Transactional
    @PostMapping("/batch")
    public void batch(@Valid @RequestBody Batch batch,@RequestAttribute("aqp.member") Member member){
        project.lock();
        if(new HashSet<>(batch.items()).size()!=batch.items().size())throw invalid("修订不能重复");
        for(var ref:batch.items()){
            var revisions=db.queryForList("SELECT revision FROM aqp_case_revision WHERE case_id=? ORDER BY revision DESC LIMIT 1 FOR UPDATE",
                    Integer.class,ref.caseId().toString());
            if(!revisions.equals(List.of(ref.revision())))throw conflict("用例已修订，请刷新核对");
            switch(batch.action()){
                case "SUBMIT" -> collections.review(new Decision(ref,"SUBMIT",batch.reason()),member);
                case "ADD" -> {
                    if(batch.target()==null || standards.expired(collections.resolve(ref),true))throw invalid("选择有效修订和目标集合");
                }
                default -> {
                    boolean off="DISABLE".equals(batch.action());
                    if(db.update("UPDATE aqp_case_revision SET disabled=? WHERE case_id=? AND revision=? AND disabled<>?",
                            off,ref.caseId().toString(),ref.revision(),off)!=1)throw conflict("启停状态已变化，请刷新后选择");
                    db.update("INSERT INTO aqp_case_action(case_id,revision,actor,state,remark) VALUES(?,?,?,?,?)",
                            ref.caseId().toString(),ref.revision(),member.name(),off?"DISABLED":"ENABLED",batch.reason());
                }
            }
        }
        if("ADD".equals(batch.action())) collections.append(batch.target(),batch.items().stream().map(collections::resolve).toList());
    }

    /** 读取精确版本的审核、执行、问题与冻结影响。历史快照始终不改写。
     * @param id 业务题号
     * @param revision 修订号
     * @return 审核事件、最近执行、关联问题和受影响快照
     */
    @GetMapping("/cases/{id}/{revision}")
    public Map<String,Object> impact(@PathVariable UUID id,@PathVariable int revision){
        String key=id.toString();
        return Map.of("decisions",db.queryForList("""
            SELECT actor,state,remark,created_at FROM aqp_decision WHERE case_id=? AND revision=?
            UNION ALL SELECT actor,state,remark,created_at FROM aqp_case_action WHERE case_id=? AND revision=? ORDER BY created_at DESC
            """,key,revision,key,revision),"runs",db.queryForList("""
            SELECT run_id,trial_id,status,completed_at,result->>'$.verdict' AS verdict FROM aqp_trial
            WHERE spec->>'$.caseId'=? AND spec->>'$.revision'=? ORDER BY id DESC LIMIT 100
            """,key,String.valueOf(revision)),"issues",db.queryForList("""
            SELECT issue_id,cause FROM aqp_issue WHERE JSON_CONTAINS(required_items,JSON_OBJECT('caseId',?,'revision',?))
            OR JSON_CONTAINS(original_items,JSON_OBJECT('caseId',?,'revision',?))
            """,key,revision,key,revision),"frozen",db.queryForList("""
            SELECT snapshot_id,title FROM aqp_suite_snapshot WHERE JSON_CONTAINS(items,JSON_OBJECT('caseId',?,'revision',?))
            """,key,revision));
    }
}
