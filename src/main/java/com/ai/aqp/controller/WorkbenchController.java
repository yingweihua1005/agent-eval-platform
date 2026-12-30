package com.ai.aqp.controller;

import com.ai.aqp.security.Member;
import com.ai.aqp.dto.ReviewPolicy;
import com.ai.aqp.service.impl.WorkbenchService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * 为工作台首页汇总数据，接收工单转交、人工质检和实验登记请求。
 *
 * <p>统一工作台的聚合视图和独立人工操作。身份始终由本机过滤器提供。</p>
 */
@RestController
@RequestMapping("/aqp/v1/console")
@RequiredArgsConstructor
public class WorkbenchController {
    private final WorkbenchService service;

    /**
     * 查询工作台首页的近期双版本对比趋势和批次执行进度。
     *
     * @return 工作台首页数据
     */
    @GetMapping("/overview")
    public Map<String,Object> overview() { return service.overview(); }

    /**
     * 查询人工质检记录。
     *
     * @param page 从零开始的页码
     * @param kind 来源筛选，空值表示不限
     * @param state 待审、已审或人机分歧
     * @return 人工质检记录，第二十六行只用于提示下一页
     */
    @GetMapping("/inspections")
    public List<Map<String,Object>> inspections(@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="") String kind,@RequestParam(defaultValue="") String state) {
        return service.inspections(page,kind,state);
    }

    /**
     * 转交质检的工单内容。
     *
     * <p>仅使用脱敏工单别名去重，正文由评测员在导入前确认。</p>
     *
     * @param alias 脱敏工单别名
     * @param question 用户原问题
     * @param answer 客服原回答
     */
    public record Handoff(@NotBlank @Size(max=64) String alias, @NotBlank @Size(max=2000) String question,
                          @NotBlank @Size(max=4000) String answer) {}

    /**
     * 登记提交前已脱敏的接管工单，供审核员质检。
     *
     * @param form 转交质检的工单内容
     * @param actor 执行操作的认证账号
     */
    @PostMapping("/handoffs")
    public void handoff(@Valid @RequestBody Handoff form, @RequestAttribute("aqp.member") Member actor) {
        service.handoff(form,actor);
    }

    /**
     * 人工质检提交内容。
     *
     * <p>人工判定绑定不可编辑的来源，只能由独立审核员提交。</p>
     *
     * @param kind 来源类型
     * @param source 来源记录编号
     * @param problem 问题类型
     * @param decision 审核结论
     * @param reason 判定依据
     */
    public record Inspection(@NotNull @Pattern(regexp="ONLINE|TRIAL|HANDOFF") String kind,
            @NotNull UUID source, @NotNull @Pattern(regexp="PASS|FAIL|UNKNOWN") String decision,
            @NotBlank @Size(max=1000) String reason,
            @Pattern(regexp="NONE|INTENT|RETRIEVAL|UNSUPPORTED|BEHAVIOR|POLICY|TOOL|SLOW|OTHER") String problem) {}

    /**
     * 保存审核员对指定来源的人工判定。
     *
     * <p>只追加人工意见，重复提交不得修改首份判定。</p>
     *
     * @param form 人工质检提交内容
     * @param actor 执行操作的认证账号
     */
    @PostMapping("/inspections")
    public void inspect(@Valid @RequestBody Inspection form, @RequestAttribute("aqp.member") Member actor) {
        service.inspect(form,actor);
    }

    /**
     * 业务观察实验的登记请求。
     *
     * <p>预注册业务观察指标和每组最少有效反馈数，策略版本必须是当前值。</p>
     *
     * @param title 实验标题
     * @param metric 观察指标
     * @param minimum 每组最低有效反馈数
     * @param days 观察天数
     * @param hypothesis 待验证的假设
     * @param policy 当前策略版本
     */
    public record Experiment(@NotBlank @Size(max=100) String title,
            @NotNull @Pattern(regexp="CSAT|SOLVED|BAD") String metric,
            @Min(1) @Max(1000000) int minimum, @Min(1) @Max(90) int days,
            @NotBlank @Size(max=500) String hypothesis, @NotNull @Valid ReviewPolicy policy) {}

    /**
     * 登记业务观察实验。
     *
     * @param form 业务观察实验的登记请求
     * @param actor 执行操作的认证账号
     * @return 实验绑定的质检策略
     */
    @PostMapping("/experiments")
    public ReviewPolicy experiment(@Valid @RequestBody Experiment form, @RequestAttribute("aqp.member") Member actor) {
        return service.experiment(form,actor);
    }

    /**
     * 查询指定版本的实验进展和反馈指标。
     *
     * @param version 质检策略版本号
     * @return 指定版本的实验进展和反馈指标
     */
    @GetMapping("/experiments")
    public Map<String,Object> experiments(@RequestParam(required=false) Long version) {
        return service.experiments(version);
    }

    /**
     * 列出工作台操作审计记录。
     *
     * <p>可追溯事件不返回口令、原始签名、客户问题或完整回答。</p>
     *
     * @return 工作台操作审计记录
     */
    @GetMapping("/audit")
    public List<Map<String,Object>> audit() { return service.audit(); }
    /** 质检流程动作。首判保存在原表，后续仅追加。
     * @param kind 来源类别
     * @param source 来源编号
     * @param action 指派、请求复核或提交复核
     * @param assignee 指派时必填审核账号
     * @param problem 复核时必填问题类型
     * @param decision 复核结论
     * @param reason 操作或判定依据
     */
    public record InspectionAction(@NotNull @Pattern(regexp="ONLINE|TRIAL|HANDOFF") String kind,@NotNull UUID source,
            @NotNull @Pattern(regexp="ASSIGN|REQUEST|REVIEW") String action,@Size(max=40) String assignee,
            @Pattern(regexp="NONE|INTENT|RETRIEVAL|UNSUPPORTED|BEHAVIOR|POLICY|TOOL|SLOW|OTHER") String problem,
            @Pattern(regexp="PASS|FAIL|UNKNOWN") String decision,@NotBlank @Size(max=1000) String reason){}

    /** 只允许当前项目内的评测人员指派、审核人员复核。
     * @param form 请求内容
     * @param actor 当前身份
     */
    @PostMapping("/inspection-actions")
    public void act(@Valid @RequestBody InspectionAction form,@RequestAttribute("aqp.member") Member actor){
        service.act(form,actor);
    }

    /** 查询操作历史和可选审核员。
     * @param kind 来源类型
     * @param source 来源编号
     * @param actor 当前身份
     * @return 已追加动作及允许指派的账号
     */
    @GetMapping("/inspection-actions")
    public Map<String,Object> actions(@RequestParam String kind,@RequestParam UUID source,@RequestAttribute("aqp.member") Member actor){
        return service.actions(kind,source.toString(),actor);
    }
}
