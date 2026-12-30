package com.ai.aqp.controller;

import com.ai.aqp.security.Member;
import com.ai.aqp.dto.*;
import com.ai.aqp.dto.Workflow.*;
import com.ai.aqp.repository.StandardRepository;
import com.ai.aqp.service.impl.*;
import jakarta.validation.Valid;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * 提供用例审批、题集发布、问题复验和报告复核的工作流接口。
 *
 * <p>本机独立工作台。身份由认证过滤器注入，不接受请求正文指定角色。</p>
 */
@RestController
@RequestMapping("/aqp/v1/workflow")
@RequiredArgsConstructor
public class WorkflowController {
    private final StandardRepository standards;
    private final com.ai.aqp.service.impl.CaseCatalog catalog;
    private final CollectionService collections;
    private final IssueService issues;
    private final ReportService reports;
    private final RegradeService regrades;

    /**
     * 对试次追加独立评分。
     *
     * <p>对原试次追加一次独立评分，操作键用于识别重复提交。</p>
     *
     * @param trial 评测试次编号
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @param actor 执行操作的认证账号
     */
    @PostMapping("/trials/{trial}/regrade")
    public void regrade(@PathVariable UUID trial,@RequestHeader("Idempotency-Key") UUID key,
                        @RequestAttribute("aqp.member") Member actor) {
        regrades.append(trial,key,actor.name());
    }
    private final ReportReviewService reviews;

    /**
     * 提交批次报告的复核结论。
     *
     * <p>以当前审核身份提交指定批次的复核意见。</p>
     *
     * @param actor 执行操作的认证账号
     * @param input 针对指定报告的复核请求
     */
    @PostMapping("/report-reviews")
    public void reviewReport(@RequestAttribute("aqp.member") Member actor,@Valid @RequestBody ReportDecision input) {
        reviews.record(input,actor);
    }
    private final ImportService imports;
    private final com.ai.aqp.repository.ProjectRepository project;

    /**
     * 登记经审核的用例修订替换关系。
     *
     * <p>批准同题修订替换，保留原报告。</p>
     *
     * @param actor 执行操作的认证账号
     * @param input 用例修订替换申请
     */
    @PostMapping("/replacements")
    public void replace(@RequestAttribute("aqp.member") Member actor,@Valid @RequestBody Replacement input) {
        collections.replace(input,actor);
    }

    /**
     * 录入题目并按需归集。
     *
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @param input 录入用例及可选归集目标
     * @return 保存后的用例修订
     */
    @PostMapping("/entries")
    public CaseItem create(@RequestHeader("Idempotency-Key") UUID key,@Valid @RequestBody Entry input) {
        return collections.create(input,key);
    }

    /**
     * 返回登录账号、用例修订、题集、项目保护范围、变更记录和候选批次，供工作台初始化。
     *
     * @param actor 执行操作的认证账号
     * @return 当前用户的题库、审核及集合信息
     */
    @GetMapping
    public Map<String,Object> state(@RequestAttribute("aqp.member") Member actor) {
        return Map.of("actor",actor.name(),"member",actor,"cases",standards.list(),"groups",collections.groups(),"protection",project.protectedItems(),
                "catalog",catalog.lookup(),"changes",project.changes(),"candidate",project.candidate());
    }

    /**
     * 提交用例的送审或审核决定。
     *
     * @param actor 执行操作的认证账号
     * @param input 用例审核请求
     */
    @PostMapping("/reviews")
    public void decide(@RequestAttribute("aqp.member") Member actor,@RequestBody @Valid Decision input) {
        collections.review(input,actor);
    }

    /**
     * 预检导入文件。
     *
     * <p>只预检导入内容，返回逐行状态和确认摘要。</p>
     *
     * @param input 批量导入的文件内容与确认信息
     * @return 逐行检查结果与确认摘要
     */
    @PostMapping("/imports/preview")
    public ImportService.Batch preview(@Valid @RequestBody ImportService.Input input) { return imports.preview(input); }

    /**
     * 确认并执行批量导入。
     *
     * @param key 关联本次导入明细的批次编号，重复提交仍需重新核对预检摘要
     * @param input 批量导入的文件内容与确认信息
     * @return 各行处理结果与新增用例
     */
    @PostMapping("/imports")
    public ImportService.Batch commit(@RequestHeader("Idempotency-Key") UUID key,
                                      @Valid @RequestBody ImportService.Input input) { return imports.commit(input,key); }

    /**
     * 保存题集草稿。
     *
     * @param id 题集编号
     * @param input 待发布的题集草稿
     * @return 题集编号
     */
    @PostMapping("/groups/{id}")
    public UUID draft(@PathVariable UUID id,@Valid @RequestBody Draft input) {
        return collections.save(id,input);
    }

    /**
     * 将当前草稿发布为带固定修订内容的题集快照。
     *
     * <p>将指定代次的草稿冻结为不可变版本。</p>
     *
     * @param id 题集编号
     * @param generation 页面读取到的题集代次
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @return 带固定修订内容的题集快照
     */
    @PostMapping("/groups/{id}/versions")
    public SuiteSnapshot publish(@PathVariable UUID id,@RequestParam int generation,
                                 @RequestHeader("Idempotency-Key") UUID key) {
        return collections.publish(id,generation,key);
    }

    /**
     * 查询批次评测报告。
     *
     * <p>读取批次指标、判分明细和当前复核条件。</p>
     *
     * @param id 评测批次编号
     * @return 批次评测报告
     */
    @GetMapping("/reports/{id}")
    public ReportService.Report report(@PathVariable UUID id) { return reports.report(id); }

    /**
     * 比对两批执行结果。
     *
     * <p>按基线在前、当前批次在后的顺序对比试次。</p>
     *
     * @param id 评测批次编号
     * @param baseline 基线批次编号
     * @return 按位置关联的试次差异
     */
    @GetMapping("/reports/{id}/comparison")
    public List<ReportService.Pair> compare(@PathVariable UUID id,@RequestParam UUID baseline) {
        return reports.compare(baseline,id);
    }

    /**
     * 查询问题单及其验证进度。
     *
     * @return 问题单及其验证进度
     */
    @GetMapping("/issues")
    public List<Issue> issues() { return issues.list(); }

    /**
     * 根据失败试次登记问题。
     *
     * <p>将已确认的失败试次关联到新问题或既有问题。</p>
     *
     * @param input 从异常试次发起的问题单
     * @return 新建或复用的问题编号
     */
    @PostMapping("/issues")
    public UUID open(@Valid @RequestBody OpenIssue input) { return issues.open(input); }

    /**
     * 提交问题复测、全量回归或判据纠错，返回对应的验证批次。
     *
     * @param id 问题单编号
     * @param mode 本次问题验证的阶段或操作类型
     * @param actor 当前认证账号。纠错、复测和回归均传递实际身份
     * @param action 本次验证的修复说明和预期状态
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @return 本次验证批次回执
     */
    @PostMapping("/issues/{id}/{mode:verify|regress|correct}")
    public RunReceipt advance(@PathVariable UUID id,@PathVariable String mode,
                              @RequestAttribute("aqp.member") Member actor, @Valid @RequestBody Action action,@RequestHeader("Idempotency-Key") UUID key) {
        return issues.advance(id,mode,action,key,actor);
    }
    /** 更新问题单资料或推动人工步骤。
     * @param id 问题编号
     * @param form 操作与依据
     * @param member 真实操作人
     */
    @PostMapping("/issues/{id}/actions")
    public void action(@PathVariable UUID id,@Valid @RequestBody IssueChange form,@RequestAttribute("aqp.member") Member member){
        issues.change(id,form,member);
    }
}
