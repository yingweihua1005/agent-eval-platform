package com.ai.aqp.service;

import static com.ai.aqp.exception.EvaluationException.conflict;
import static com.ai.aqp.exception.EvaluationException.invalid;

import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.config.AqpProperties;
import com.ai.aqp.dto.RunDetail;
import com.ai.aqp.dto.RunPlan;
import com.ai.aqp.dto.RunPreview;
import com.ai.aqp.dto.RunRequest;
import com.ai.aqp.dto.RunTarget;
import com.ai.aqp.dto.TrialDetail;
import com.ai.aqp.exception.EvaluationException;
import com.ai.aqp.grader.AnswerTextGrader;
import com.ai.aqp.repository.SuiteSnapshotRepository;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 预检与提交使用同一套规则，提交时根据当前靶场配置重新生成计划。 */
@Component
@RequiredArgsConstructor
public class RunPlanner {

    private final AqpProperties properties;
    private final com.ai.aqp.config.JudgeProperties judge;

    @org.springframework.beans.factory.annotation.Autowired
    private com.ai.aqp.client.AskSseClient agent;

    /** 判据版本与身份均参与计划摘要。无签名环境仅允许探索。 */
    public RunPlan.Environment environment() {
        return agent==null?null:environment(agent.manifest());
    }

    /** 配对任务使用各自签名清单，控制端工作身份、判分策略与裁判端点始终同源。 */
    public RunPlan.Environment environment(String manifest) {
        return new RunPlan.Environment(manifest,agent.binding(judge.url()),
                "criteria-v3/metrics-2.2.3",judgeVersion());
    }

    /** 将语义判分协议与裁判模型名绑定，未启用裁判时返回空串。 */
    public String judgeVersion() {
        return judge.ready() ? "gold-v3/" + judge.model() : "";
    }
    @org.springframework.beans.factory.annotation.Autowired
    private FrozenTargets frozenTargets;

    /** 复核、全量接续及诊断使用同一套授权规则。 */
    public boolean current(RunPlan plan) {
        if(plan.request().versionId()==null)
            return plan.agentPort()==target().agentPort() && plan.build().equals(target().build())
                    && Objects.equals(plan.environment(),environment());
        return frozenTargets.accessible(plan) && environment(plan.environment().agent()).equals(plan.environment());
    }

    /** 从已登记的真实清单解析运行部署，调用者不能传入自定义地址。 */
    public com.ai.aqp.dto.Duel.Version verified(UUID id) { return frozenTargets.checked(id); }

    private final CaseValidator validator;
    private final SuiteSnapshotRepository snapshots;

    /** 调度和预检共用目标定义，避免执行版本漂移。 */
    public RunTarget target() {
        return new RunTarget(properties.build(), properties.agentPort(), AnswerTextGrader.VERSION);
    }

    /** 先校验规模和快照，再按需读取父批次。 */
    public RunPreview preview(RunRequest input, Function<UUID, RunDetail> loadParent) {
        if(input.versionId()==null)return preview(input,loadParent,null,null,null);
        var v=verified(input.versionId());
        var build=FrozenTargets.profile(v.manifest()).path("build").asText();
        return preview(input,loadParent,new RunTarget(build,v.port(),target().grader()),environment(v.manifest()),null);
    }

    /** 双版本只允许服务端指定已冻结的端点，沿用原有的题目、版本和执行规模限制。 */
    public RunPreview preview(RunRequest input, Function<UUID, RunDetail> loadParent, RunTarget branch,
                              RunPlan.Environment frozen,RunPlan.Arm arm) {
        int total = input.items().size() * input.repeats();
        if (input.snapshotId() != null && !snapshots.find(input.snapshotId())
                .orElseThrow(EvaluationException::missing).items().equals(input.items())) {
            throw conflict("题目或修订与固定题集不一致");
        }
        // 仅持久化修订可分段。临时题维持原有上限，避免大请求绕开题库。
        if (total>2500 || (input.parentId()==null && input.items().size()>500))
            throw invalid("单任务最多 500 题、2500 试次，请按集合拆分");
        if ((total>100 || input.parentId()==null && input.items().size()>50)
                && input.items().stream().anyMatch(i->i.caseId()==null))
            throw invalid("大批量运行请先保存题目");
        // 快照全量要求清单完全一致，选测只要求每个修订来自指定版本，两种范围不能混用。
        if (input.sourceVersion()!=null) {
            var source=snapshots.find(input.sourceVersion()).orElseThrow(EvaluationException::missing);
            if (input.snapshotId()!=null || input.selection()!=null || !source.items().containsAll(input.items()))
                throw conflict("选测内容不属于来源集合版本");
        }
        if (!input.sourceTrials().isEmpty() && (input.parentId() == null || input.repeats() != 1
                || input.sourceTrials().size() != total || new HashSet<>(input.sourceTrials()).size() != total)) {
            throw invalid("请逐一指定原批失败的执行记录");
        }
        validator.checkItems(input.items(), input.parentId() != null);
        if (input.parentId() != null) {
            checkParent(input, loadParent.apply(input.parentId()));
        }
        RunTarget target = branch==null ? target() : branch;
        boolean gold = input.items().stream().anyMatch(i -> i.spec().gold() != null);
        if (gold && !judge.ready()) throw invalid("金标回归需先配置裁判模型，仍可运行文本测试");
        var plan = new RunPlan(target.build(), target.agentPort(), gold ? judgeVersion() : target.grader(), input,branch==null?environment():frozen,arm);
        return new RunPreview(plan, PlanCodec.digest(plan), total);
    }

    /** 整批重跑严格复用原输入。部分复测逐条核对原执行，不能仅按题号去重。 */
    private void checkParent(RunRequest input, RunDetail parent) {
        var originalPlan=parent.run().plan();
        if(originalPlan.comparison()!=null) {
            // 只允许选取真实失败位置复现，不把单臂批次变成全量回归候选。
            if(input.sourceTrials().isEmpty() || input.snapshotId()!=null || input.sourceVersion()!=null ||
                    !UUID.fromString(originalPlan.comparison().versionId()).equals(input.versionId()))
                throw conflict("双版本分支只能按原版本复现失败位置，整批请在对比分析中重跑");
        } else if(!Objects.equals(input.versionId(),originalPlan.request().versionId())) {
            throw conflict("原批次的执行版本不可替换，请另建任务");
        }
        if (!"DONE".equals(parent.run().status())) {
            throw invalid("复测只允许使用已完成批次的原题修订");
        }
        if (input.sourceTrials().isEmpty()) {
            var original = parent.run().plan().request();
            if (!original.items().equals(input.items()) || original.repeats() != input.repeats()
                    || !Objects.equals(original.sourceVersion(),input.sourceVersion())
                    || !Objects.equals(original.snapshotId(), input.snapshotId())) {
                throw invalid("整批重跑需要相同用例和重复次数");
            }
            return;
        }
        var trials = parent.trials().stream().collect(Collectors.toMap(TrialDetail::id, Function.identity()));
        for (int i = 0; i < input.sourceTrials().size(); i++) {
            var trial = trials.get(input.sourceTrials().get(i).toString());
            if (trial == null) {
                throw invalid("执行不属于原批次");
            }
            if (!trial.item().equals(input.items().get(i)) || trial.result() == null
                    || !Set.of("FAIL", "ERROR").contains(trial.result().verdict())) {
                throw invalid("请核对复测范围与原题修订");
            }
        }
    }
}
