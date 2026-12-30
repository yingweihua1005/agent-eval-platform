package com.ai.aqp.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.UUID;

/**
 * 定义题库审批、集合发布、问题跟踪与报告复核共用的数据结构。
 *
 * <p>管理操作仅接受修订引用，由服务端恢复正式评测内容。</p>
 */
public final class Workflow {
    /** 仅组织工作流的输入和查询结果类型。 */
    private Workflow() {}

    /**
     * 精确指向一道题的某次修订。
     *
     * <p>题目及其固定修订，防止审核对象随题库编辑漂移。</p>
     *
     * @param caseId 用例编号
     * @param revision 修订序号
     */
    public record Ref(@NotNull UUID caseId, @Min(1) int revision) {
        /**
         * 提取用例的编号与修订引用。
         *
         * @param i 要提取编号与修订号的用例
         * @return 用例的编号与修订引用
         */
        public static Ref of(CaseItem i) { return new Ref(i.caseId(), i.revision()); }
    }
    /**
     * 用例审核请求。
     *
     * @param ref 用例修订
     * @param action 审核动作
     * @param remark 审核说明
     */
    public record Decision(@Valid @NotNull Ref ref, @NotBlank String action,
                           @NotBlank @Size(max=512) String remark) {}
    /**
     * 供工作台查看的用例审核信息。
     *
     * <p>把原始用例和对应修订的审核状态、依据及意见一起展示。</p>
     *
     * @param item 用例内容
     * @param state 审核状态
     * @param basis 标注依据
     * @param actor 操作人
     * @param opinion 审核意见
     */
    public record Standard(CaseItem item, String state, String basis, String actor, String opinion) {}
    /**
     * 待发布的题集草稿。
     *
     * <p>可编辑集合的成员和版本号，generation 用于并发更新检查。</p>
     *
     * @param title 题集名称
     * @param kind 题集类别
     * @param members 有序修订引用
     * @param generation 并发校验版本号
     */
    public record Draft(@NotBlank @Size(max=80) String title,
                        @Pattern(regexp="DATA|GOLD|REGRESSION") @NotNull String kind,
                        @NotNull @Size(max=500) List<@Valid @NotNull Ref> members, int generation) {}
    /**
     * 题集草稿与发布历史。
     *
     * <p>同一集合的当前草稿及历次发布版本。</p>
     *
     * @param id 题集编号
     * @param draft 当前草稿
     * @param versions 已发布版本
     */
    public record Group(UUID id, Draft draft, List<Version> versions) {}
    /**
     * 题集的一次发布。
     *
     * @param number 版本序号
     * @param snapshot 对应的不可变快照
     */
    public record Version(int number, SuiteSnapshot snapshot) {}
    /**
     * 从异常试次发起的问题单。
     *
     * <p>以具体失败试次发起归因，并附加负责人、原因和关联修订。</p>
     *
     * @param trialId 来源试次编号
     * @param owner 负责人
     * @param cause 问题根因
     * @param related 关联用例修订
     * @param title 业务标题，省略时使用原问题
     * @param category 问题分类
     * @param severity 严重程度
     */
    public record OpenIssue(@NotNull UUID trialId, @NotBlank @Size(max=80) String owner,
                            @NotBlank @Size(max=512) String cause,
                            @NotNull @Size(max=49) List<@Valid @NotNull Ref> related,@Size(max=120) String title,
                            @Size(max=60) String category,@Pattern(regexp="P[0-3]") String severity) {}

    /** 问题推进请求，状态只能由服务端根据动作及实际验证结果转换。
     * @param expected 最近操作行号，历史单无操作时传零
     * @param action 维护、确认、开始、提交修复或关闭
     * @param owner 负责人
     * @param title 问题标题
     * @param category 分类
     * @param severity 严重程度
     * @param note 本次操作的业务依据
     * @param fixVersion 提交复验时的修复版本
     */
    public record IssueChange(@NotNull @Min(0) Long expected,@NotNull @Pattern(regexp="EDIT|CONFIRM|START|READY|CLOSE") String action,
            @NotBlank @Size(max=40) String owner,@NotBlank @Size(max=120) String title,
            @NotBlank @Size(max=60) String category,@NotNull @Pattern(regexp="P[0-3]") String severity,
            @NotBlank @Size(max=1000) String note,@Size(max=120) String fixVersion){}
    /**
     * 发起问题验证的请求。
     *
     * <p>提交修复说明及预期进度和题目范围，防止在旧页面上推进问题。</p>
     *
     * @param fix 修复说明
     * @param base 全量回归可选的已发布回归测试集快照编号，省略时仍须覆盖现有保护项
     * @param expectedSeq 页面读取到的最新验证步骤序号，尚无步骤时传 0，用于拒绝过期提交
     * @param expectedItems 预期验证的用例修订
     * @param versionId 目标版本编号
     */
    public record Action(@NotBlank @Size(max=256) String fix, UUID base, @NotNull @Min(0) Long expectedSeq, List<@Valid @NotNull Ref> expectedItems, UUID versionId) {
        /**
         * 构造未指定目标版本的问题验证请求，保留待验证的修订和预期步骤号。
         *
         * @param fix 修复说明
         * @param base 全量回归使用的可选回归测试集快照编号
         * @param expectedSeq 当前步骤序号
         * @param expectedItems 预期验证的用例修订
         */
        public Action(String fix,UUID base,Long expectedSeq,List<Ref> expectedItems) {
            this(fix,base,expectedSeq,expectedItems,null);
        }
    }
    /**
     * 问题单的一次验证记录。
     *
     * @param seq 步骤序号
     * @param runId 验证批次编号
     * @param phase 当前阶段
     * @param fix 修复说明
     * @param status 执行状态
     * @param passed 是否通过
     * @param actor 操作人
     * @param sourceTrial 来源试次编号
     */
    public record Step(long seq, String runId, String phase, String fix, String status, boolean passed, String actor,String sourceTrial) {}
    /**
     * 问题单及其验证过程。
     *
     * <p>汇总问题当前范围、原始依据、复发事件和正式验证历史。</p>
     *
     * @param id 问题编号
     * @param origin 建立问题单的原始试次编号，用于读取失败证据
     * @param owner 负责人
     * @param cause 根因
     * @param items 必测用例
     * @param state 当前状态
     * @param steps 验证步骤
     * @param events 关联事件
     * @param sourceId 来源编号
     * @param original 初始用例
     * @param baselineBuild 基线构建标识
     * @param history 业务动作历史，最新在前
     */
    public record Issue(UUID id, String origin, String owner, String cause, List<CaseItem> items,
                        String state, List<Step> steps, List<Incident> events, String sourceId,
                        List<CaseItem> original, String baselineBuild,List<java.util.Map<String,Object>> history) {}
    /**
     * 问题关联的一次异常执行。
     *
     * <p>指向一次实际发生的失败及其所属批次。</p>
     *
     * @param trialId 试次编号
     * @param runId 批次编号
     * @param created 发生时间
     */
    public record Incident(String trialId,String runId,String created) {}
    /**
     * 用例修订替换申请。
     *
     * <p>申请用同一题的新修订替代旧修订并保留变更原因。</p>
     *
     * @param oldRef 被替换的修订
     * @param newRef 新修订
     * @param reason 替换理由
     */
    public record Replacement(@NotNull @Valid Ref oldRef,@NotNull @Valid Ref newRef,
                              @NotBlank @Size(max=512) String reason) {}
    /**
     * 接收用例的题集草稿。
     *
     * @param id 题集编号
     * @param generation 草稿版本号
     */
    public record Destination(@NotNull UUID id, @Min(1) int generation) {}
    /**
     * 录入用例及可选归集目标。
     *
     * <p>保存题目时可同步加入指定集合。</p>
     *
     * @param item 待录入用例
     * @param target 目标题集，空时仅入库
     */
    public record Entry(@Valid @NotNull CaseItem item,@Valid Destination target) {}
    /**
     * 保留原判的追加评分记录。
     *
     * <p>一次独立重判的结果及操作者，原判仍保留。</p>
     *
     * @param seq 重判序号
     * @param trialId 原试次编号
     * @param created 重判时间
     * @param actor 操作人
     * @param result 新判分结果
     */
    public record Regrade(long seq,String trialId,String created,String actor,TrialResult result) {}
    /**
     * 针对指定报告的复核请求。
     *
     * <p>将报告意见绑定到提交时核对过的报告摘要。</p>
     *
     * @param runId 批次编号
     * @param digest 待复核内容摘要
     * @param decision 复核结论
     * @param reason 决策理由
     */
    public record ReportDecision(@NotNull UUID runId, @NotBlank String digest,
            @NotNull @Pattern(regexp="HOLD|OBSERVE") String decision,
            @NotBlank @Size(max=512) String reason) {}
    /**
     * 已保存的报告复核意见。
     *
     * <p>展示报告决策、依据、操作者和记录时间。</p>
     *
     * @param decision 复核结论
     * @param reason 复核依据
     * @param actor 复核人
     * @param created 提交时间
     */
    public record Opinion(String decision,String reason,String actor,String created) {}
    /**
     * 试次与历次复测的关联。
     *
     * <p>保留原始试次、直接父试次和重复序号，用于精确配对。</p>
     *
     * @param trialId 当前试次编号
     * @param root 根试次标识
     * @param parent 上游试次标识
     * @param ordinal 同一道题的重复序号，首次执行从 1 开始，部分复测沿用父试次序号
     */
    public record Lineage(String trialId, String root, String parent, int ordinal) {}
}
