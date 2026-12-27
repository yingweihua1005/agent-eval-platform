package com.ai.aqp.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.UUID;

/** 管理操作仅接受修订引用，由服务端恢复正式评测内容。 */
public final class Workflow {
    /** 仅组织工作流的输入和查询结果类型。 */
    private Workflow() {}

    /** 题目及其固定修订，防止审核对象随题库编辑漂移。 */
    public record Ref(@NotNull UUID caseId, @Min(1) int revision) {
        /** 从完整用例提取可供服务端重新读取的修订引用。 */
        public static Ref of(CaseItem i) { return new Ref(i.caseId(), i.revision()); }
    }
    /** 针对指定修订的审核动作与说明。 */
    public record Decision(@Valid @NotNull Ref ref, @NotBlank String action,
                           @NotBlank @Size(max=512) String remark) {}
    /** 把原始用例和对应修订的审核状态、依据及意见一起展示。 */
    public record Standard(CaseItem item, String state, String basis, String actor, String opinion) {}
    /** 可编辑集合的成员和版本号，generation 用于并发更新检查。 */
    public record Draft(@NotBlank @Size(max=80) String title,
                        @Pattern(regexp="DATA|GOLD|REGRESSION") @NotNull String kind,
                        @NotNull @Size(max=500) List<@Valid @NotNull Ref> members, int generation) {}
    /** 同一集合的当前草稿及历次发布版本。 */
    public record Group(UUID id, Draft draft, List<Version> versions) {}
    /** 将集合内的版本序号关联到固定题集快照。 */
    public record Version(int number, SuiteSnapshot snapshot) {}
    /** 以具体失败试次发起归因，并附加负责人、原因和关联修订。 */
    public record OpenIssue(@NotNull UUID trialId, @NotBlank @Size(max=80) String owner,
                            @NotBlank @Size(max=512) String cause,
                            @NotNull @Size(max=49) List<@Valid @NotNull Ref> related) {}
    /** 提交修复说明及预期进度和题目范围，防止在旧页面上推进问题。 */
    public record Action(@NotBlank @Size(max=256) String fix, UUID base, @NotNull @Min(0) Long expectedSeq, List<@Valid @NotNull Ref> expectedItems, UUID versionId) {
        /** 原有验证方式保持默认靶场行为。 */
        public Action(String fix,UUID base,Long expectedSeq,List<Ref> expectedItems) {
            this(fix,base,expectedSeq,expectedItems,null);
        }
    }
    /** 记录一次验证的阶段、运行批次、结果和操作人。 */
    public record Step(long seq, String runId, String phase, String fix, String status, boolean passed, String actor,String sourceTrial) {}
    /** 汇总问题当前范围、原始依据、复发事件和正式验证历史。 */
    public record Issue(UUID id, String origin, String owner, String cause, List<CaseItem> items,
                        String state, List<Step> steps, List<Incident> events, String sourceId,
                        List<CaseItem> original, String baselineBuild) {}
    /** 指向一次实际发生的失败及其所属批次。 */
    public record Incident(String trialId,String runId,String created) {}
    /** 申请用同一题的新修订替代旧修订并保留变更原因。 */
    public record Replacement(@NotNull @Valid Ref oldRef,@NotNull @Valid Ref newRef,
                              @NotBlank @Size(max=512) String reason) {}
    /** 指定写入的集合及调用方最后看到的草稿版本。 */
    public record Destination(@NotNull UUID id, @Min(1) int generation) {}
    /** 保存题目时可同步加入指定集合。 */
    public record Entry(@Valid @NotNull CaseItem item,@Valid Destination target) {}
    /** 一次独立重判的结果及操作者，原判仍保留。 */
    public record Regrade(long seq,String trialId,String created,String actor,TrialResult result) {}
    /** 将报告意见绑定到提交时核对过的报告摘要。 */
    public record ReportDecision(@NotNull UUID runId, @NotBlank String digest,
            @NotNull @Pattern(regexp="HOLD|OBSERVE") String decision,
            @NotBlank @Size(max=512) String reason) {}
    /** 展示报告决策、依据、操作者和记录时间。 */
    public record Opinion(String decision,String reason,String actor,String created) {}
    /** 保留原始试次、直接父试次和重复序号，用于精确配对。 */
    public record Lineage(String trialId, String root, String parent, int ordinal) {}
}
