package com.ai.aqp.controller;

import com.ai.aqp.dto.*;
import com.ai.aqp.dto.Workflow.*;
import com.ai.aqp.repository.StandardRepository;
import com.ai.aqp.service.impl.*;
import jakarta.validation.Valid;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** 本机独立工作台。身份由认证过滤器注入，不接受请求正文指定角色。 */
@RestController
@RequestMapping("/aqp/v1/workflow")
@RequiredArgsConstructor
public class WorkflowController {
    private final StandardRepository standards;
    private final CollectionService collections;
    private final IssueService issues;
    private final ReportService reports;
    private final RegradeService regrades;

    /** 对原试次追加一次独立评分，操作键用于识别重复提交。 */
    @PostMapping("/trials/{trial}/regrade")
    public void regrade(@PathVariable UUID trial,@RequestHeader("Idempotency-Key") UUID key,
                        @RequestAttribute("aqp.actor") String actor) {
        regrades.append(trial,key,actor);
    }
    private final ReportReviewService reviews;

    /** 以当前审核身份提交指定批次的复核意见。 */
    @PostMapping("/report-reviews")
    public void reviewReport(@RequestAttribute("aqp.actor") String actor,@Valid @RequestBody ReportDecision input) {
        reviews.record(input,actor);
    }
    private final ImportService imports;
    private final com.ai.aqp.repository.ProjectRepository project;

    /** 批准同题修订替换，保留原报告。 */
    @PostMapping("/replacements")
    public void replace(@RequestAttribute("aqp.actor") String actor,@Valid @RequestBody Replacement input) {
        collections.replace(input,actor);
    }

    /** 保存题目并可同步加入指定草稿。 */
    @PostMapping("/entries")
    public CaseItem create(@RequestHeader("Idempotency-Key") UUID key,@Valid @RequestBody Entry input) {
        return collections.create(input,key);
    }

    /** 一次返回当前角色、题库修订、集合、项目保护范围和候选批次。 */
    @GetMapping
    public Map<String,Object> state(@RequestAttribute("aqp.actor") String actor) {
        return Map.of("actor",actor,"cases",standards.list(),"groups",collections.groups(),"protection",project.protectedItems(),
                "changes",project.changes(),"candidate",project.candidate());
    }

    /** 对指定修订送审或作出审核决定。 */
    @PostMapping("/reviews")
    public void decide(@RequestAttribute("aqp.actor") String actor,@RequestBody @Valid Decision input) {
        collections.review(input,actor);
    }

    /** 只预检导入内容，返回逐行状态和确认摘要。 */
    @PostMapping("/imports/preview")
    public ImportService.Batch preview(@Valid @RequestBody ImportService.Input input) { return imports.preview(input); }

    /** 按确认摘要提交可新增行并关联本次导入编号。 */
    @PostMapping("/imports")
    public ImportService.Batch commit(@RequestHeader("Idempotency-Key") UUID key,
                                      @Valid @RequestBody ImportService.Input input) { return imports.commit(input,key); }

    /** 新建或按预期代次更新集合草稿。 */
    @PostMapping("/groups/{id}")
    public UUID draft(@PathVariable UUID id,@Valid @RequestBody Draft input) {
        return collections.save(id,input);
    }

    /** 将指定代次的草稿冻结为不可变版本。 */
    @PostMapping("/groups/{id}/versions")
    public SuiteSnapshot publish(@PathVariable UUID id,@RequestParam int generation,
                                 @RequestHeader("Idempotency-Key") UUID key) {
        return collections.publish(id,generation,key);
    }

    /** 读取批次指标、判分明细和当前复核条件。 */
    @GetMapping("/reports/{id}")
    public ReportService.Report report(@PathVariable UUID id) { return reports.report(id); }

    /** 按基线在前、当前批次在后的顺序对比试次。 */
    @GetMapping("/reports/{id}/comparison")
    public List<ReportService.Pair> compare(@PathVariable UUID id,@RequestParam UUID baseline) {
        return reports.compare(baseline,id);
    }

    /** 列出问题及各自的复验进度。 */
    @GetMapping("/issues")
    public List<Issue> issues() { return issues.list(); }

    /** 将已确认的失败试次关联到新问题或既有问题。 */
    @PostMapping("/issues")
    public UUID open(@Valid @RequestBody OpenIssue input) { return issues.open(input); }

    /** 按路径选择修复复验、全量回归或审核人确认的判据纠错。 */
    @PostMapping("/issues/{id}/{mode:verify|regress|correct}")
    public RunReceipt advance(@PathVariable UUID id,@PathVariable String mode,
                              @RequestAttribute("aqp.actor") String actor, @Valid @RequestBody Action action,@RequestHeader("Idempotency-Key") UUID key) {
        return issues.advance(id,mode,action,key,"correct".equals(mode) ? actor : "evaluator");
    }
}
