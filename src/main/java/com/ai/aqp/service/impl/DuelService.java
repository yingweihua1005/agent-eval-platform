package com.ai.aqp.service.impl;

import com.ai.aqp.client.TargetFleet;
import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.*;
import com.ai.aqp.dto.Duel.*;
import com.ai.aqp.repository.*;
import com.ai.aqp.service.RunPlanner;
import com.ai.aqp.service.RunService;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import static com.ai.aqp.exception.EvaluationException.*;

/**
 * 管理被测目标和冻结版本，编排两侧批次的预检、提交、取消与对照分析。
 *
 * <p>目标登记、版本冻结与双版本试验。所有远程探测都在获取项目锁之前完成。</p>
 */
@Service
@RequiredArgsConstructor
public class DuelService {
    private final TargetFleet fleet;
    private final com.ai.aqp.service.FrozenTargets targets;
    private final DuelRepository store;
    private final RunPlanner planner;
    private final RunServiceImpl runs;
    private final SuiteSnapshotRepository suites;
    private final StandardRepository standards;
    private final RunRepository batches;
    private final TrialRepository trials;
    private final LineageRepository lineage;
    private final ProjectRepository project;
    private final TransactionTemplate transaction;
    private final ReportService reports;

    /** 仅模型、构建、提示及能力选项可作为变量，权限、身份、账本和隔离域不得变动。 */
    private static final Set<String> ALLOWED=Set.of("model","modelEndpoint","build","prompt","routing","retrieval",
            "knowledgeVersion","knowledgeEnabled","maxTasks","maxParallel","taskTimeout","turnInputTokens",
            "budgetEnabled","historyTokens","encoding","generationTimeout","memoryPolicy","mainTools","tools","mcpEnabled","maxInput","maxCompletion");

    /**
     * 解析运行清单的配置字段。
     *
     * <p>冻结清单是签名原文，不能对解析后的字段重新排序替代原始签名。</p>
     *
     * @param raw 部署配置原文
     * @return 运行清单的配置字段
     */
    private static JsonNode fields(String raw) {return PlanCodec.decode(raw,JsonNode.class);}

    /**
     * 计算供冻结或提交时核对的摘要。
     *
     * <p>将确认动作绑定到曾经向用户展示的同一份快照。</p>
     *
     * @param value 参与摘要计算的实验信息
     * @return 供冻结或提交时核对的摘要
     */
    private static String digest(Object value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(PlanCodec.encode(value).getBytes(StandardCharsets.UTF_8)));
        } catch(java.security.NoSuchAlgorithmException e) {throw new IllegalStateException(e);}
    }

    /**
     * 读取已授权端口和实验目录。
     *
     * <p>目录读取不对各个目标轮询，单台服务离线不阻塞历史记录。</p>
     *
     * @return 已授权端口和实验目录
     */
    public Catalog catalog(){return store.catalog(fleet.ports());}

    /**
     * 登记新的被测目标。
     *
     * @param input 被测目标登记请求
     * @param actor 执行操作的认证账号
     * @return 新的被测目标
     * @throws com.ai.aqp.exception.EvaluationException 端口未授权、部署清单核验失败或目标名称、端口已占用时
     */
    public Target register(Registration input,String actor) {
        fleet.verified(input.port());
        try {return store.add(input,actor);}
        catch(DuplicateKeyException e){throw conflict("名称或端口已经登记");}
    }

    /**
     * 按页面读取的版本更新部署目标的名称和启用状态。
     *
     * <p>停用不删除版本或打断已经确认的离线任务。</p>
     *
     * @param id 被测目标编号
     * @param input 被测目标修改请求
     * @param actor 执行操作的认证账号
     * @return 目标名称与启用状态对应的最新记录
     * @throws com.ai.aqp.exception.EvaluationException 目标名称已占用或待修改的目标版本已经过期时
     */
    @Transactional
    public Target edit(UUID id,Edit input,String actor) {
        if(input.enabled())fleet.client(store.target(id.toString(),false).port());
        try {return store.edit(id.toString(),input,actor);}
        catch(DuplicateKeyException e){throw conflict("目标名称已存在");}
    }

    /**
     * 探测目标的实时清单和摘要。
     *
     * <p>只有当前验签成功的真实部署可供冻结。</p>
     *
     * @param id 被测目标编号
     * @return 目标的实时清单和摘要
     * @throws com.ai.aqp.exception.EvaluationException 探测目标已停用或无法取得可信部署清单时
     */
    public Probe probe(UUID id) {
        var t=store.target(id.toString(),false);
        if(!t.enabled())throw conflict("目标已停用");
        String raw=fleet.verified(t.port());
        com.ai.aqp.service.FrozenTargets.profile(raw);
        return new Probe(t,raw,digest(List.of(t,raw)));
    }

    /**
     * 保存经确认的冻结版本。
     *
     * <p>二次采集并比对快照，防止探测页打开后再部署造成版本名指向另一份配置。</p>
     *
     * @param id 被测目标编号
     * @param input 将目标固化为可复现版本的请求
     * @param actor 执行操作的认证账号
     * @return 经确认的冻结版本
     * @throws com.ai.aqp.exception.EvaluationException 探测后部署或目标信息已变化，或同一目标下版本名称重复时
     */
    public Version freeze(UUID id,Freeze input,String actor) {
        var current=probe(id);
        if(!current.digest().equals(input.digest())||current.target().generation()!=input.generation())
            throw conflict("部署或目标信息已变，请重新检测");
        try {
            return transaction.execute(status->{
                // 远程探测在事务外完成。入库前用共享锁重读目标，防止探测后名称或启用状态被并发更新。
                if(!store.target(id.toString(),true).equals(current.target()))throw conflict("目标信息已更新");
                return store.freeze(current.target(),input,current.manifest(),actor);
            });
        } catch(DuplicateKeyException e){throw conflict("同一目标版本名不可重复，已有版本不可覆盖");}
    }

    /**
     * 比较两个版本的运行配置差异。
     *
     * <p>显示所有真实差异，即使其中包含不可作为实验变量的字段也不隐藏。</p>
     *
     * @param left 基线版本编号
     * @param right 候选版本编号
     * @return 两个版本的运行配置差异
     */
    public List<Diff> differences(UUID left,UUID right) {
        return DuelCoverage.differences(store.version(left.toString()).manifest(),store.version(right.toString()).manifest());
    }

    /**
     * 对照父实验的基线、候选、题集和重复次数给出来源说明。仅修改标题等信息仍归为原配置重跑。
     *
     * @param r 待核查来源的实验请求
     * @return 实验来源
     * @throws com.ai.aqp.exception.EvaluationException 作为复现来源的实验尚未结束时
     */
    private String origin(Request r) {
        if(r.parentId()==null)return "独立创建";
        var parent=find(r.parentId());
        if(!Set.of("DONE","CANCELLED").contains(parent.baseState()) ||
                !Set.of("DONE","CANCELLED").contains(parent.nextState()))throw conflict("来源实验还未结束");
        var p=parent.request();
        var changed=new ArrayList<String>();
        if(!r.baseline().equals(p.baseline()))changed.add("基线");
        if(!r.candidate().equals(p.candidate()))changed.add("候选");
        if(!r.snapshotId().equals(p.snapshotId()))changed.add("题集");
        if(r.repeats()!=p.repeats())changed.add("重复次数");
        return changed.isEmpty()?"按原配置重跑":"派生任务 · 变更"+String.join("、",changed);
    }

    /**
     * 按批次核对试次归属和当前部署，返回打开诊断页面需要的定位信息。
     *
     * @param run 评测批次编号
     * @param trial 评测试次编号
     * @return 不可访问时只返回 available=false，可访问时额外返回端口、轮次号和尝试号
     */
    public Map<String,Object> diagnostic(UUID run,UUID trial) {
        var record=runs.detail(run);
        var plan=record.run().plan();
        var row=record.trials().stream().filter(t->t.id().equals(trial.toString())).findFirst()
                .orElseThrow(com.ai.aqp.exception.EvaluationException::missing);
        var trace=row.result()==null?null:row.result().trace();
        if(!plan.accepts(trace)||!targets.accessible(plan))return Map.of("available",false);
        return Map.of("available",true,"port",plan.agentPort(),"turn",trace.turnId(),"attempt",trace.attemptNo());
    }

    /**
     * 核对冻结版本对应的可用目标。
     *
     * <p>只允许预先登记且仍然在运行的不可变版本。</p>
     *
     * @param version 已冻结的目标及其部署清单
     * @return 冻结版本对应的可用目标
     * @throws com.ai.aqp.exception.EvaluationException 目标已停用、端口已改变或运行配置偏离冻结快照时
     */
    private Target check(Version version) {
        com.ai.aqp.service.FrozenTargets.profile(version.manifest());
        var target=store.target(version.targetId(),false);
        if(!target.enabled()||target.port()!=version.port())throw conflict("目标已停用或端口变化");
        if(!fleet.verified(version.port()).equals(version.manifest()))
            throw conflict(version.label()+" 已偏离冻结快照，请恢复部署或冻结新版本");
        return target;
    }

    /**
     * 提交前已核验的两侧目标与执行计划。
     *
     * <p>只在服务端内存中持有已核验的计划。预检后提交仍会重新读取真实部署。</p>
     *
     * @param preview 实验预览
     * @param left 基线目标
     * @param right 候选目标
     * @param a 基线计划预览
     * @param b 候选计划预览
     */
    private record Prepared(Preview preview,Target left,Target right,RunPreview a,RunPreview b) {}

    /**
     * 预检单侧实验的执行计划。
     *
     * <p>计划绑定冻结版本，但实际配对编号在事务提交时才分配。</p>
     *
     * @param v 该侧的冻结版本
     * @param request 批次用例、重复次数和来源信息
     * @param side 实验中的基线侧或候选侧
     * @return 单侧实验的执行计划
     */
    private RunPreview arm(Version v,RunRequest request,String side) {
        var target=new RunTarget(fields(v.manifest()).get("build").asText(),v.port(),planner.target().grader());
        return planner.preview(request,runs::detail,target,planner.environment(v.manifest()),new RunPlan.Arm("",side,v.id()));
    }

    /**
     * 校验两侧部署与试题并生成可供提交的对比计划。
     *
     * <p>预检只接收冻结题集编号，不允许客户端替换题干、期望或执行顺序。</p>
     *
     * @param input 双版本对比的实验设计
     * @return 可供提交的对比计划
     * @throws com.ai.aqp.exception.EvaluationException 目标无法同时执行、控制条件或变量声明与快照不符，或题集缺少判据时
     */
    private Prepared prepare(Request input) {
        var a=store.version(input.baseline().toString());
        var b=store.version(input.candidate().toString());
        if(a.port()==b.port())throw invalid("两个版本必须位于可同时执行的不同目标");
        var diff=differences(input.baseline(),input.candidate());
        var actual=new TreeSet<String>();
        for(var change:diff) {
            if(!ALLOWED.contains(change.field()))throw conflict("控制条件不一致："+change.field());
            actual.add(change.field());
        }
        if(actual.isEmpty())throw invalid("两侧运行配置完全一致，请选择有实际变更的版本");
        // 变更声明要与部署清单的实际差异完全一致。先比数量，再比集合，重复声明也会被拒绝。
        if(input.variables().size()!=actual.size() || !actual.equals(new TreeSet<>(input.variables())))
            throw conflict("声明变量与真实差异不一致，请核对 "+String.join("、",actual));
        var suite=suites.find(input.snapshotId()).orElseThrow(com.ai.aqp.exception.EvaluationException::missing);
        if(!Set.of("GOLD","REGRESSION","DATA").contains(standards.kind(input.snapshotId()))
                || suite.items().isEmpty() || suite.items().stream().anyMatch(i->!i.spec().executable()))
            throw invalid("请选择已冻结且每题均有判据的评测集、金标集或回归测试集");
        var request=new RunRequest(suite.items(),input.repeats(),null,List.of(),input.snapshotId());
        runs.checkLimits(request.items().size()*request.repeats()*2,input.parentId());
        runs.validateScope(request,false);
        Target x=check(a),y=check(b);
        var left=arm(a,request,"BASELINE");
        var right=arm(b,request,"CANDIDATE");
        var warnings=new ArrayList<String>();
        warnings.add("预计问答 "+(left.total()*2)+" 次，裁判最多 "+
                (suite.items().stream().filter(i->i.spec().gold()!=null).count()*input.repeats()*2)+" 次，实际费用未知");
        if(diff.size()>1)warnings.add("多个变量同时变化，仅评价整体差异，不归因为某一个变量");
        if("DATA".equals(standards.kind(input.snapshotId())))warnings.add("评测集可能包含未审核修订，仅供探索");
        if(List.of(a,b).stream().anyMatch(v->"UNPINNED".equals(fields(v.manifest()).path("knowledgeVersion").asText())))
            warnings.add("知识库版本未锁定，涉及知识的结论仅供观察");
        // 覆盖不足仍可提交探索实验。覆盖结果与两侧目标、计划摘要一起参与确认，防止预检和提交使用不同条件。
        var coverage=DuelCoverage.inspect(diff,request);
        if(!coverage.sufficient())warnings.add("变更能力覆盖不足，仅可探索，不能确认修复或放行");
        String hash=digest(List.of(input,x,y,left.planDigest(),right.planDigest(),coverage));
        return new Prepared(new Preview(hash,suite.title(),left.total()*2,diff,warnings,coverage,origin(input)),x,y,left,right);
    }

    /**
     * 生成双版本实验的预检结果。
     *
     * <p>返回用户确认所需的规模、变量和限制。</p>
     *
     * @param input 双版本对比的实验设计
     * @return 双版本实验的预检结果
     */
    public Preview preview(Request input){return prepare(input).preview();}

    /**
     * 创建单侧评测批次。
     *
     * <p>配对复用现有试次和血缘表，不创建正式发布候选，也不改动项目保护范围。</p>
     *
     * @param experiment 所属双版本实验编号
     * @param initial 当前侧的初始预检计划
     * @return 新批次编号
     */
    private String enqueue(String experiment,RunPreview initial) {
        String id=UUID.randomUUID().toString();
        var p=initial.plan();
        // 预检时实验号占位为空，入队时补上正式实验号，再按最终计划重新计算该批次摘要。
        var branch=new RunPlan.Arm(experiment,p.comparison().side(),p.comparison().versionId());
        var plan=new RunPlan(p.build(),p.agentPort(),p.grader(),p.request(),p.environment(),branch);
        batches.insert(id,UUID.randomUUID(),new RunPreview(plan,PlanCodec.digest(plan),initial.total()));
        trials.enqueue(id,p.request());
        lineage.bind(id,p.request());
        return id;
    }

    /**
     * 对已按提交键查出的实验，比对预检摘要和完整请求，防止同键重试复用另一份实验。
     *
     * @param job 已登记的对比实验
     * @param source 附带预检摘要的实验提交请求
     * @return 与原请求一致的已有实验
     * @throws com.ai.aqp.exception.EvaluationException 同一提交编号已经绑定其他对比任务时
     */
    private Job same(Job job,Submission source) {
        if(!job.digest().equals(source.digest())||!job.request().equals(source.request()))
            throw conflict("同一提交编号已用于其他对比任务");
        return job;
    }

    /**
     * 提交实验并关联两侧批次。
     *
     * <p>锁内复查两侧状态与题目有效性，原子提交两批；任何一个分支失败都会完整回滚。</p>
     *
     * @param source 附带预检摘要的实验提交请求
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @param actor 执行操作的认证账号
     * @return 新建或复用的实验
     * @throws com.ai.aqp.exception.EvaluationException 预检后版本、配置或目标启停状态改变，或提交编号已被其他任务占用时
     */
    public Job submit(Submission source,UUID key,String actor) {
        String id=key.toString();
        var prior=store.find(id);
        if(prior.isPresent())return same(prior.get(),source);
        var plan=prepare(source.request());
        if(!source.digest().equals(plan.preview().digest()))throw conflict("预检后配置或版本发生变化");
        return transaction.execute(status->{
            project.lock();
            // 远程预检期间另一请求可能已完成提交。拿到项目锁后再次检查，避免创建第二对批次。
            var existing=store.find(id);
            if(existing.isPresent())return same(existing.get(),source);
            for(var t:List.of(plan.left(),plan.right()))
                if(!store.target(t.id(),true).equals(t))throw conflict("目标启停状态已经变化");
            runs.checkLimits(plan.preview().total(),source.request().parentId());
            runs.validateScope(plan.a().plan().request(),true);
            // 两批试次、来源和对照关系必须一起提交，否则单侧成功会留下无法配对的实验。
            String left=enqueue(id,plan.a());
            String right=enqueue(id,plan.b());
            if(source.request().parentId()!=null) {
                // 派生实验只继承同侧且用例和重复序号一致的位置，避免基线与候选的失败记录交叉关联。
                var old=find(source.request().parentId());
                lineage.inheritMatching(left,old.baseRun());
                lineage.inheritMatching(right,old.nextRun());
            }
            return store.insert(id,source,left,right,actor);
        });
    }

    /**
     * 读取指定实验及两侧运行状态。
     *
     * <p>不存在的实验返回明确的资源错误。</p>
     *
     * @param id 双版本实验编号
     * @return 指定实验及两侧运行状态
     */
    private Job find(UUID id) {
        return store.find(id.toString()).orElseThrow(com.ai.aqp.exception.EvaluationException::missing);
    }

    /**
     * 取消实验关联的两批执行。
     *
     * <p>同时停发两侧后续试次，已发往真实 Agent 的请求仍保留结果。</p>
     *
     * @param id 双版本实验编号
     */
    @Transactional
    public void cancel(UUID id) {
        var job=find(id);
        // 从基线批次即可查出配对的两个批次，统一按基线、候选的顺序取消，避免重复调用。
        runs.cancel(UUID.fromString(job.baseRun()));

    }

    /**
     * 生成指定实验的双版本分析报告。
     *
     * <p>两个原始报告和作业状态在同一事务读取，避免轮询时跨越完成时刻。</p>
     *
     * @param id 双版本实验编号
     * @return 指定实验的双版本分析报告
     */
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Analysis analyze(UUID id) {
        var job=find(id);
        var r=job.request();
        return DuelAnalysis.compare(job,store.version(r.baseline().toString()),store.version(r.candidate().toString()),
                differences(r.baseline(),r.candidate()),reports.report(UUID.fromString(job.baseRun())),
                reports.report(UUID.fromString(job.nextRun())),standards.kind(r.snapshotId()),origin(r));
    }
}
