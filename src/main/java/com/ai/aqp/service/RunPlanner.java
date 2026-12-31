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

/**
 * 核验题目和目标环境，展开重复次数，生成可在提交时复核的执行计划。
 *
 * <p>预检与提交使用同一套规则，提交时根据当前靶场配置重新生成计划。</p>
 */
@Component
@RequiredArgsConstructor
public class RunPlanner {

    private final AqpProperties properties;
    /** 仅作本实例的启动标识，健康状态由控制库维护。 */
    private final String instance=UUID.randomUUID().toString();

    /** @return 本实例的客服执行器标识，普通项目无标识 */
    public String workerKey() {
        return aics()?instance:null;
    }
    private final com.ai.aqp.config.JudgeProperties judge;
    private final com.ai.aqp.grader.JudgePolicies policies;

    @org.springframework.beans.factory.annotation.Autowired
    private com.ai.aqp.client.AskSseClient agent;

    /**
     * 获取默认目标的执行环境快照。
     *
     * <p>判据版本与身份均参与计划摘要。无签名环境仅允许探索。</p>
     *
     * @return 默认目标的环境快照，未装配问答客户端时返回 null
     */
    public RunPlan.Environment environment() {
        return agent==null?null:environment(agent.manifest());
    }

    /**
     * 根据目标清单构建包含裁判配置的执行环境快照。
     *
     * <p>配对任务使用各自签名清单，控制端工作身份、判分策略与裁判端点始终同源。</p>
     *
     * @param manifest 被测服务返回的运行清单
     * @return 包含裁判配置的执行环境快照
     */
    public RunPlan.Environment environment(String manifest) {
        return environment(manifest,true);
    }

    /**
     * 纯规则客服计划不绑定未使用的裁判。旧协议编码保持不变。
     * @param manifest 已认证原文
     * @param gold 是否有行为金标
     * @return 冻结的依赖
     */
    public RunPlan.Environment environment(String manifest,boolean gold) {
        if (aics()) {
            return new RunPlan.Environment(manifest, agent.binding(gold?judge.url():""),
                    "aics-criteria-v1/aics-metrics-v1",gold?judgeVersion():"");
        }
        return new RunPlan.Environment(manifest,agent.binding(judge.url()),
                "criteria-v4/metrics-"+com.ai.aqp.service.impl.MetricArchive.VERSION,judgeVersion());
    }

    /**
     * 确定当前裁判协议和模型版本，未启用时为空串。
     *
     * <p>将语义判分协议与裁判模型名绑定，未启用裁判时返回空串。</p>
     *
     * @return 当前裁判协议和模型版本，未启用时为空串
     */
    public String judgeVersion() {
        if(!judge.ready())return "";
        var p=policies.current();
        if (aics() && (!agent.aics().judgeAllowed(judge.url()) || p.version()<=0
                || p.dimensions().isEmpty() || !Set.of("relevance","compliant").containsAll(p.dimensions()))) return "";
        return p.enabled() && judge.ready() && p.model().equals(judge.model())?"gold-v4/"+p.version()+"/"+p.model():"";
    }
    @org.springframework.beans.factory.annotation.Autowired
    private FrozenTargets frozenTargets;

    /**
     * 核验计划是否仍符合当前部署与授权条件。
     *
     * @param plan 已冻结的执行计划
     * @return 计划是否仍符合当前部署与授权条件
     */
    public boolean current(RunPlan plan) {
        if (plan.customerEvaluation()) {
            return aics() && plan.agentPort()==target().agentPort() && plan.build().equals(target().build())
                    && (plan.request().versionId()==null || frozenTargets.accessible(plan))
                    && matches(plan.environment(),agent.manifest());
        }
        // 默认任务对比当前端口、构建和环境。显式选版的任务另查目标授权，并复核控制端身份与判分配置。
        if(plan.request().versionId()==null)
            return plan.agentPort()==target().agentPort() && plan.build().equals(target().build())
                    && Objects.equals(plan.environment(),environment());
        return frozenTargets.accessible(plan) && environment(plan.environment().agent()).equals(plan.environment());
    }

    /**
     * 查询已核验的冻结版本。
     *
     * <p>从已登记的真实清单解析运行部署，调用者不能传入自定义地址。</p>
     *
     * @param id 冻结版本编号
     * @return 已核验的冻结版本
     */
    public com.ai.aqp.dto.Duel.Version verified(UUID id) { return frozenTargets.checked(id); }

    /** @param expected 冻结依赖
     * @param manifest 当前已核签原文
     * @return 身份与实际使用的裁判版本均符合预期
     */
    public boolean matches(RunPlan.Environment expected,String manifest) {
        if (expected==null || !aics() || !customer().trusted(expected)) return false;
        var live=environment(manifest,!expected.judge().isEmpty());
        return live.agent().equals(expected.agent()) && live.binding().equals(expected.binding())
                && live.policy().equals(expected.policy()) && live.judge().equals(expected.judge());
    }

    /** @return 当前是否允许派发至客服目标 */
    public boolean targetEnabled() {
        return aics() && agent.timeoutSeconds()>0;
    }

    /** @return 当前重判的裁判策略、地址与主体摘要 */
    public String judgeBinding() {
        String version=judgeVersion();
        if (version.isBlank()) throw conflict("客服裁判未获授权");
        return com.ai.aqp.codec.EvaluationWire.digest(version+"/"+agent.binding(judge.url()));
    }

    /**
     * 核对已保存计划是否属于当前授权的执行范围，防止读历史时顺带取得跨目标写权限。
     * @param plan 原批次的冻结计划
     * @return 同适配器且端口已授权。旧版多目标由已登记的目标列表限定
     */
    public boolean handles(RunPlan plan) {
        return plan.customerEvaluation()==aics() && frozenTargets.authorized(plan.agentPort());
    }

    /** @return 部署是否绑定单一客服目标 */
    public boolean aics() {
        return agent != null && agent.isAics();
    }

    /** 原有审批工作流是行为金标准入的唯一来源。 */
    @org.springframework.beans.factory.annotation.Autowired
    private com.ai.aqp.repository.StandardRepository approvedStandards;

    /** @return 当前部署的客服证据核验器，旧目标拒绝跨协议访问 */
    public com.ai.aqp.client.AicsClient customer() {
        return agent.aics();
    }

    private final CaseValidator validator;
    private final SuiteSnapshotRepository snapshots;

    /**
     * 读取调度和预检使用的默认目标。
     *
     * <p>调度和预检共用目标定义，避免执行版本漂移。</p>
     *
     * @return 调度和预检使用的默认目标
     */
    public RunTarget target() {
        return new RunTarget(properties.build(), properties.agentPort(), AnswerTextGrader.VERSION,
                aics()?com.ai.aqp.codec.EvaluationWire.PROTOCOL:null);
    }

    /**
     * 预检普通评测批次。
     *
     * <p>指定版本时先核验部署清单，再用实际构建和端口生成计划。未指定版本时由通用预检流程读取默认环境。</p>
     *
     * @param input 评测批次的题目和执行参数
     * @param loadParent 按编号读取父批次详情的函数
     * @return 执行计划、试次总数和确认摘要
     */
    public RunPreview preview(RunRequest input, Function<UUID, RunDetail> loadParent) {
        if(input.versionId()==null)return preview(input,loadParent,null,null,null);
        var v=verified(input.versionId());
        var build=FrozenTargets.profile(v.manifest()).path("build").asText();
        return preview(input,loadParent,new RunTarget(build,v.port(),target().grader()),
                environment(v.manifest(),input.items().stream().anyMatch(i->i.spec().gold()!=null)),null);
    }

    /**
     * 结合冻结目标与实验归属预检批次。
     *
     * <p>双版本只允许服务端指定已冻结的端点，沿用原有的题目、版本和执行规模限制。</p>
     *
     * @param input 评测批次的题目和执行参数
     * @param loadParent 按编号读取父批次详情的函数
     * @param branch 本次指定的运行目标
     * @param frozen 预检冻结的运行环境
     * @param arm 当前批次在双版本实验中的归属，可空
     * @return 绑定具体部署的计划预览
     * @throws com.ai.aqp.exception.EvaluationException 题集或来源不匹配、规模超限、复测范围无效，或金标题缺少裁判配置时
     */
    public RunPreview preview(RunRequest input, Function<UUID, RunDetail> loadParent, RunTarget branch,
                              RunPlan.Environment frozen,RunPlan.Arm arm) {
        for (int i = 0; i < input.items().size(); i++) {
            var spec = input.items().get(i).spec();
            if (aics()) {
                com.ai.aqp.grader.AicsGrader.validate(spec, i + 1);
                if (spec.gold()!=null && (input.items().get(i).caseId()==null
                        || !approvedStandards.approved(input.items().get(i),false)))
                    throw invalid("第"+(i+1)+"题：行为金标需先保存并审核通过");
            } else if (spec.aics() != null) {
                throw invalid("旧协议不能执行客服断言");
            }
        }
        int total = input.items().size() * input.repeats();
        if (input.snapshotId() != null && !snapshots.find(input.snapshotId())
                .orElseThrow(EvaluationException::missing).items().equals(input.items())) {
            throw conflict("题目或修订与固定题集不一致");
        }
        // 2500 次上限适用于全部任务，500 题上限只针对新批次。复测时同一题的多个失败位置可能各占一行。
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
        // 部分复测的每个新位置必须唯一对应一个原试次，因此每题只展开一次，原重复序号由来源表继承。
        if (!input.sourceTrials().isEmpty() && (input.parentId() == null || input.repeats() != 1
                || input.sourceTrials().size() != total || new HashSet<>(input.sourceTrials()).size() != total)) {
            throw invalid("请逐一指定原批失败的执行记录");
        }
        validator.checkItems(input.items(), input.parentId() != null);
        if (input.parentId() != null) {
            checkParent(input, loadParent.apply(input.parentId()));
        }
        if(branch==null && agent!=null && agent.timeoutSeconds()==0) throw conflict("默认目标已停用");
        RunTarget target = branch==null ? target() : branch;
        boolean gold = input.items().stream().anyMatch(i -> i.spec().gold() != null);
        if (gold && judgeVersion().isBlank()) throw invalid("金标回归需先配置裁判模型，仍可运行文本测试");
        // 任一题含金标时，整个计划绑定裁判协议和模型，实际调用裁判仍由每道题的金标决定。
        var active=branch!=null?frozen:aics()?environment(agent.manifest(),gold):environment();
        if (aics()) {
            active=customer().freeze(active);
            var limits=FrozenTargets.profile(active.agent()).path("limits");
            int length=limits.path("maxQuestionChars").asInt(0);
            int bytes=limits.path("maxEvidenceBytes").asInt(0);
            if (length<1 || bytes<1 || bytes>131072 || limits.path("maxConcurrentTrials").asInt(0)<1
                    || input.items().stream().anyMatch(i->i.spec().question().length()>length))
                throw invalid("客服清单容量缺失或题目、证据超过两端限制");
        }
        var plan = new RunPlan(target.build(), target.agentPort(), gold ? judgeVersion() : target.grader(), input,active,arm);
        if(agent!=null && (plan.environment()==null || plan.environment().agent().isBlank()))
            throw conflict("目标未提供有效签名，请先检查连接");
        if (aics() && input.parentId()!=null
                && !Objects.equals(plan.environment(),loadParent.apply(input.parentId()).run().plan().environment()))
            throw conflict("客服目标版本已变化，不能同版复现");
        return new RunPreview(plan, PlanCodec.digest(plan), total);
    }

    /**
     * 核对已完成父批次的执行版本和复测范围。整批重跑检查有序用例、重复次数、来源版本和快照编号，部分复测按原试次逐条核验。
     *
     * @param input 评测批次的题目和执行参数
     * @param parent 父批次计划及原始试次明细
     * @throws com.ai.aqp.exception.EvaluationException 父批次不可复测、执行版本被替换，或重跑范围与原题修订、试次状态不符时
     */
    private void checkParent(RunRequest input, RunDetail parent) {
        var originalPlan=parent.run().plan();
        if (!handles(originalPlan)) throw conflict("复测需连接原批次获授权的目标，请勿跨目标重放");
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
        // 整批重跑比较完整有序输入。部分复测则逐个核对所选记录是否为原批的 FAIL 或 ERROR。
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
