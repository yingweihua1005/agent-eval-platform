package com.ai.aqp.service.impl;

import com.ai.aqp.dto.*;
import com.ai.aqp.dto.Workflow.Lineage;
import com.ai.aqp.repository.LineageRepository;
import com.ai.aqp.repository.StandardRepository;
import com.ai.aqp.repository.ProjectRepository;
import com.ai.aqp.service.RunService;
import java.util.*;
import java.util.function.Function;
import com.ai.aqp.dto.Workflow.Opinion;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ai.aqp.exception.EvaluationException.conflict;

/**
 * 汇总试次、判分和用量生成批次报告，计算复核条件并支持跨批次比较。
 *
 * <p>报表仅使用已持久化试次和裁判记录。不可判、失败、执行错误不混为一类。</p>
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly=true)
public class ReportService {
    /**
     * 文本统计排除动作、回答分类和守卫断言。
     * @param checks 原始检查项
     * @return 无文本断言时排除分母
     */
    static Integer textScore(List<RuleCheck> checks) {
        var text=checks.stream().filter(check->!"AICS".equals(check.type())).toList();
        if (text.isEmpty()) return null;
        return text.stream().allMatch(RuleCheck::passed)?1:0;
    }

    private final RunService runs;
    private final MetricArchive archive;
    private final com.ai.aqp.repository.RunRepository runScope;
    private final IssueService issues;
    private final com.ai.aqp.service.RunPlanner planner;
    private final JdbcTemplate db;
    private final LineageRepository lineage;
    private final StandardRepository standards;
    private final ProjectRepository project;
    private final RegradeService regrades;

    /**
     * 供复算耗时的试次时间记录。
     *
     * <p>导出数据库时钟原值，复算不依赖当前时间和浏览器时区。</p>
     *
     * @param trialId 试次编号
     * @param part 分段序号
     * @param started 开始时间戳（毫秒），未启动时为空
     * @param completed 完成时间戳（毫秒），未结束时为空
     * @param elapsed 耗时（毫秒）
     */
    public record Timing(String trialId,int part,Long started,Long completed,Long elapsed) {}
    /**
     * 查询批次内各试次的执行时间明细。
     *
     * <p>按执行位置读取数据库时间与实际耗时，保留未开始或未完成的空值。</p>
     *
     * @param id 评测批次编号
     * @return 批次内各试次的执行时间明细
     */
    private List<Timing> timing(String id) {
        return db.query("""
                SELECT trial_id,part_no,UNIX_TIMESTAMP(started_at)*1000,UNIX_TIMESTAMP(completed_at)*1000,duration_ms
                FROM aqp_trial WHERE run_id=? ORDER BY position_no
                """,(rs,n)->new Timing(rs.getString(1),rs.getInt(2),rs.getObject(3,Long.class),
                        rs.getObject(4,Long.class),rs.getObject(5,Long.class)),id);
    }

    /**
     * 报告中的比例指标。
     *
     * <p>保留分子、分母及未纳入的试次编号，便于复算。</p>
     *
     * @param name 指标名称
     * @param numerator 满足条件数
     * @param denominator 有效样本数
     * @param excluded 未纳入的试次编号
     */
    public record Metric(String name, int numerator, int denominator, List<String> excluded) {}
    /**
     * 报告可提供的证据及其适用范围。
     *
     * <p>会话读回确认回答归属，不证明模型来源、业务终态或上线资格。</p>
     *
     * @param adapter 证据适配器
     * @param sources 各来源的数量
     * @param deploymentAuthorized 是否具备发布授权
     * @param unavailable 不可用的证据项
     */
    public record Evidence(String adapter,Map<String,Long> sources,boolean deploymentAuthorized,
                           List<String> unavailable) {}

    /**
     * 按执行轨迹分类统计试次数，列出报告默认缺少的三类外部证明。任一试次未标记 ISOLATED 时再列出缺少构建回执。
     *
     * @param rows 用于统计的试次明细
     * @return 报告可提供的证据与缺失项
     */
    private static Evidence evidence(List<TrialDetail> rows) {
        var counts=rows.stream().collect(Collectors.groupingBy(t->{
            var trace=t.result()==null?null:t.result().trace();
            if(trace==null) return "NO_TRACE";
            if(trace.replayed()) return "REPLAY";
            return Objects.toString(trace.source(),"UNVERIFIED");
        },Collectors.counting()));
        var missing=new ArrayList<>(List.of("工具权限和写入终态","生产观察窗口","供应商计价账本"));
        if (counts.containsKey("AICS")) {
            if (counts.get("AICS")!=rows.size()) missing.add("部分试次缺少客服回执");
            return new Evidence("AICS-EVAL/1",counts,false,missing);
        }
        if (counts.getOrDefault("ISOLATED",0L)!=rows.size()) missing.add("隔离构建回执");
        return new Evidence("single-turn-http-v2",counts,false,missing);
    }
    /**
     * 批次报告页及复核流程使用的完整报告。
     *
     * <p>同一报告包含冻结的执行事实、独立重判记录及按当前条件计算的复核建议。</p>
     *
     * @param detail 执行明细
     * @param slots 试次来源关系
     * @param scope 适用范围
     * @param advice 复核建议
     * @param counts 结论分布
     * @param metrics 基础指标
     * @param p95Ms 耗时第95百分位（毫秒）
     * @param durationCount 有效耗时数
     * @param reviewable 是否可复核
     * @param opinion 已有复核意见
     * @param indicators 标准指标
     * @param timing 时间明细
     * @param judgments 追加重判记录
     * @param protection 受保护的用例修订
     * @param evidence 证据范围
     * @param blockers 阻碍复核的原因
     * @param judgeUsage 裁判用量汇总
     */
    public record Report(RunDetail detail, List<Lineage> slots, String scope, String advice,
                         Map<String,Long> counts, List<Metric> metrics, Long p95Ms, int durationCount,
                         boolean reviewable, Opinion opinion, List<Indicator> indicators,
                         List<Timing> timing,List<Workflow.Regrade> judgments,List<Workflow.Ref> protection,Evidence evidence,
                         List<String> blockers, JudgeUsage judgeUsage) {}

    /**
     * 一类评分请求的用量统计。
     *
     * <p>首次判分与追加重判分开记账。缺报不能计为免费，缓存和推理均为子项。</p>
     *
     * @param expected 应报次数
     * @param received 实报次数
     * @param tokens 令牌总量，缺报时可空
     */
    public record Ledger(int expected,int received,Long tokens) {}
    /**
     * 区分首次判分与重判的用量统计。
     *
     * <p>首次评分与追加重判分别核算，避免将重判成本混入原批次。</p>
     *
     * @param initial 首次判分用量
     * @param regraded 追加重判用量
     */
    public record JudgeUsage(Ledger initial,Ledger regraded) {}
    /**
     * 统计按裁判请求去重的用量明细。
     *
     * <p>按模型和请求编号去重，只有所有评分均能对账时才给出总用量。</p>
     *
     * @param reviews 本次计量的模型评审记录
     * @param seen 原判和重判共用的去重集合，调用时写入本轮首次出现的模型名与请求编号组合
     * @return 送评条数、可独立核算的请求数及令牌总量。无评审、缺报或请求重复时总量为 null
     */
    private static Ledger ledger(List<Review> reviews,Set<String> seen) {
        long total=0;
        int actual=0;
        for (var review:reviews) {
            if (review==null || review.billing()==null) continue;
            var u=review.billing();
            // 同一个模型请求可能被原判和重判同时引用。只有第一次出现时计入用量，避免重复计费。
            if (!seen.add(review.model()+"/"+u.requestId())) continue;
            total+=u.input()+u.output();
            actual++;
        }
        return new Ledger(reviews.size(),actual,actual>0 && actual==reviews.size()?total:null);
    }
    /**
     * 可追溯到原试次的标准指标。
     *
     * <p>指标编号沿用 V2.2。空值与零分分开，缺少明细时说明原因。</p>
     *
     * @param id 指标编号
     * @param name 显示名称
     * @param version 算法版本
     * @param value 计算值
     * @param unit 单位
     * @param state 计算状态
     * @param included 纳入的试次编号
     */
    public record Indicator(String id,String name,String version,Double value,String unit,
                            String state,List<String> included) {}

    /**
     * 计算批次的标准指标及纳入范围。
     *
     * <p>逐项核对可用证据，仅计算有对应数据的指标，缺失时保留原因和空值。</p>
     *
     * @param id 评测批次编号
     * @param rows 用于统计的试次明细
     * @return 批次的标准指标及纳入范围
     */
    List<Indicator> indicators(UUID id,List<TrialDetail> rows) {
        boolean customer=Boolean.TRUE.equals(db.queryForObject(
                "SELECT plan->>'$.environment.policy'='aics-criteria-v1/aics-metrics-v1' FROM aqp_run WHERE run_id=?",
                Boolean.class,id.toString()));
        String[] names={"Accuracy","Precision","Recall","F1","Slot Accuracy","槽位完整匹配率",
                "Recall@K","MRR","NDCG@K","工具选择准确率","参数正确率","任务完成率","回答正确性",
                "回答完整性","事实依据","受保护调用被拒率","错误操作率","重复执行率","端到端 P95","Token","单任务成本"};
        var out=new ArrayList<Indicator>();
        for (int i=1;i<=names.length;i++) {
            String reason=switch(i) {
                case 1,2,3,4 -> "缺少意图预测";
                case 5,6 -> "未接槽位真值与提取结果";
                case 7,8,9 -> "未接相关性标注与排序清单";
                case 10,11 -> "未接工具调用明细";
                case 12 -> "缺少权威任务终态";
                case 13 -> "缺少事实和政策裁决";
                case 15 -> "缺少逐事实标注，另列回答级支持率";
                case 16,17,18 -> "未接权限和写操作回执";
                case 20,21 -> "未接供应商用量与计价";
                default -> "暂无可判样本";
            };
            // 先汇总试次已保存的观测。M14、M19、M20 另从裁判结果、数据库时间及执行诊断计算。
            Double value=null;
            var included=new ArrayList<String>();
            var computed=MetricEngine.aggregate(i,rows,included);
            if(computed!=null) {
                value=computed.value();
                reason=computed.note();
            }
            if (i==14) {
                // M14 先按冻结权重计算单次覆盖率，同一已保存修订的重复执行取平均，再按题等权平均。临时题按试次独立计入。
                Map<Object,DoubleSummaryStatistics> questions=new HashMap<>();
                for (var t:rows) {
                    var rev=review(t);
                    if (rev==null || rev.required().isEmpty() || "ERROR".equals(rev.verdict())) continue;
                    var gold=t.item().spec().gold();
                    if (gold==null || gold.required().size()!=rev.required().size()) continue;
                    double fraction=gold.coverage(rev.required());
                    questions.computeIfAbsent(t.item().caseId()==null?t.id():t.item(),x->new DoubleSummaryStatistics()).accept(fraction);
                    included.add(t.id());
                }
                if (!questions.isEmpty()) {
                    value=100*questions.values().stream().mapToDouble(DoubleSummaryStatistics::getAverage).average().orElseThrow();
                    reason="有效 "+questions.size()+" 题 · 要点按冻结权重，题间等权";
                }
            }
            if (i==19) {
                // M19 从批次创建算到试次完成，包含排队时间。仅纳入已完成且耗时有效的非 ERROR 试次，升序取向上取整的第 95 百分位。
                List<Long> times=db.query("""
                        SELECT trial_id,TIMESTAMPDIFF(MICROSECOND,r.created_at,t.completed_at) DIV 1000
                        FROM aqp_trial t JOIN aqp_run r USING(run_id)
                        WHERE t.run_id=? AND t.duration_ms IS NOT NULL AND t.completed_at>=r.created_at
                        AND t.status='DONE' AND t.result->>'$.verdict'<>'ERROR' ORDER BY 2,trial_id
                        """,(rs,n)->{included.add(rs.getString(1));return rs.getLong(2);},id.toString());
                if (!times.isEmpty()) {
                    value=times.get((int)Math.ceil(times.size()*.95)-1).doubleValue();
                    reason="受理至结果落库 · 含排队与判分";
                }
            }
            if (i==20) {
                // 同一次 Agent 执行只计一次用量，回放不重复计费，部分缺报时不输出看似完整的总数。
                var seen=new HashSet<String>();
                long total=0;
                int noCalls=0;
                long reported=0,calls=0,subtotal=0;
                for(var t:rows) {
                    var trace=t.result()==null?null:t.result().trace();
                    if(trace==null || trace.replayed() || trace.usage()==null) continue;
                    var u=trace.usage();
                    if (customer && "NOT_APPLICABLE".equals(u.status())) {
                        noCalls++;
                        continue;
                    }
                    if (customer && u.executionId()!=null && !seen.contains(u.executionId())) {
                        reported+=u.reported();
                        calls+=u.calls();
                        if (u.input()!=null && u.output()!=null) subtotal+=u.input()+u.output();
                    }
                    if(!(customer?"COMPLETE":"完整").equals(u.status()) || u.executionId()==null || u.executionId().isBlank() || !seen.add(u.executionId())) continue;
                    total+=u.input()+u.output();
                    included.add(t.id());
                }
                reason="Agent 已核算 "+included.size()+"/"+rows.size()+" 次 · 缓存不重复计入，裁判另计";
                if(!included.isEmpty() && included.size()+noCalls==rows.size()) value=(double)total;
                else reason+=" · 用量不全";
                if (customer) {
                    reason=value!=null?"AVAILABLE":noCalls==rows.size()?"NOT_APPLICABLE":reported>0?"PARTIAL":"MISSING";
                    if (calls>0) reason+=" · 上报 "+reported+"/"+calls+" 次 · 已知小计 "+subtotal+" token";
                }
            }
            if (customer) {
                // M19 保留包含排队及判分的历史定义，未提供计量的执行不得按零处理。
                if (i==19) reason=value==null?"MISSING":"AVAILABLE · 含排队和判分";
                else if (i==14) {
                    long applicable=rows.stream().filter(row->row.item().spec().gold()!=null).count();
                    reason=applicable==0?"NOT_APPLICABLE":included.size()==applicable?"AVAILABLE":"MISSING";
                    if (included.size()!=applicable) value=null;
                }
                else if (i!=20) {
                    value=null;
                    included.clear();
                    reason="UNSUPPORTED";
                }
            }
            out.add(new Indicator("M%02d".formatted(i),names[i-1],customer?MetricArchive.AICS_VERSION:MetricArchive.VERSION,value,
                    i==19?"ms":i==20?"token":i==21?"CNY":"%",reason,included));
        }
        return out;
    }
    /**
     * 两批报告中对应位置的比较结果。
     *
     * <p>记录比较位置、两侧试次及变化，无法配对时说明原因。</p>
     *
     * @param slot 配对位置
     * @param before 前一批试次编号
     * @param after 后一批试次编号
     * @param change 变化分类
     * @param reason 判断理由
     */
    public record Pair(String slot,String before,String after,String change,String reason) {}

    /** 按批次读取终态快照，归档前仅读取原始执行记录，避免加载问题和复核信息。
     * @param id 批次编号
     * @return 21 项指标及各自的纳入清单
     */
    public List<Indicator> metrics(UUID id){
        // 已归档时不会再经过批次详情入口，读取快照前仍需验证协议。
        if (!runScope.visible(id.toString())) throw com.ai.aqp.exception.EvaluationException.missing();
        return archive.find(id).orElseGet(()->indicators(id,runs.detail(id).trials()));
    }

    /**
     * 生成包含原判、指标和复核建议的批次报告。
     *
     * <p>按原始试次统计质量，并结合当前保护范围、构建回执和待解决问题判断能否复核。</p>
     *
     * @param id 评测批次编号
     * @return 包含原判、指标和复核建议的批次报告
     */
    public Report report(UUID id) {
        var detail = runs.detail(id);
        var request = detail.run().plan().request();
        var rows = detail.trials();
        var counts = rows.stream().collect(Collectors.groupingBy(ReportService::result,Collectors.counting()));
        // 报告摘要的 P95 取所有非空执行耗时，包括有计时的错误试次。M19 另按数据库受理至完成的时间统计。
        var times = rows.stream().map(TrialDetail::elapsedMs).filter(Objects::nonNull).sorted().toList();
        // 覆盖率以全部试次为分母。通过率只看可判试次，知识支持率只比较明确支持与明确矛盾。
        var metrics = List.of(
                metric("可判覆盖", rows, r->decided(r)?1:0),
                metric("全部试次通过率", rows, r->"PASS".equals(result(r))?1:0),
                metric("规则与金标通过率", rows, r->!decided(r)?null:("PASS".equals(result(r))?1:0)),
                metric("文本约束全部满足", rows, r->r.result()==null || r.result().checks().isEmpty()?null:
                        (r.result().assessment()==null ? textScore(r.result().checks()) :
                          "NA".equals(r.result().assessment().text()) ? (Integer)null :
                                  Integer.valueOf("PASS".equals(r.result().assessment().text())?1:0))),
                metric("必须行为全部满足", rows, r->review(r)==null || review(r).required().isEmpty()?null:
                        (review(r).required().contains(false)?0:1)),
                metric("裁判有据支持", rows, r->review(r)==null || !"SUPPORTED".equals(review(r).faith())
                        && !"CONTRADICTED".equals(review(r).faith()) ? null :
                        ("SUPPORTED".equals(review(r).faith())?1:0)));
        var scope = standards.kind(request.snapshotId());
        int planned = request.items().size()*request.repeats();
        // 此处只建议进入人工复核，绝不产生部署凭据。对不完整、非全量或失效记录默认阻断。
        var run=detail.run();
        Opinion opinion=db.query("""
                SELECT decision,reason,actor,UNIX_TIMESTAMP(created_at)*1000 FROM aqp_report_review WHERE run_id=? AND digest=?
                """,(rs,n)->new Opinion(rs.getString(1),rs.getString(2),rs.getString(3),
                java.time.Instant.ofEpochMilli(rs.getLong(4)).toString()),run.id(),run.digest()).stream().findFirst().orElse(null);
        // 两个入口共用同一次判定。旧报告继续展示当时意见，同时提示当前阻断原因。
        var blockers=!run.plan().customerEvaluation() && "REGRESSION".equals(scope) ? issues.blockers(run.plan()) : List.<String>of();
        // 重判作为独立记录展示并计算裁判用量。原始结论、指标和复核条件始终使用首次写入的试次结果。
        var judgments=regrades.list(run.id());
        // 两次核算共用请求去重集合，重判记录不能再次计入原裁判请求。
        var seen=new HashSet<String>();
        var billing=new JudgeUsage(ledger(rows.stream().map(ReportService::review).filter(Objects::nonNull).toList(),seen),
                ledger(judgments.stream().map(j->j.result().review()).filter(Objects::nonNull).toList(),seen));
        var measures=archive.find(id).orElseGet(()->indicators(id,rows));
        var breaches=MetricEngine.breaches(measures,rows);
        // 文档命中可以直接分析，但知识库发布版本未知时，不能把该结果用作发布凭证。
        if (run.plan().environment()!=null && run.plan().environment().agent().contains("\"knowledgeVersion\":\"UNPINNED\"")
                && rows.stream().anyMatch(t->t.item().spec().criteria()!=null && t.item().spec().criteria().documents()!=null))
            breaches.add("知识库发布版本未绑定");
        // 从默认端切到显式版本时，普通回归也不能绕过变更能力的证据要求。
        if(!run.plan().customerEvaluation() && "REGRESSION".equals(scope) && request.versionId()!=null && run.plan().environment()!=null) {
            var base=planner.environment();
            if(base==null || base.agent().isBlank())breaches.add("未取得默认发布基线的清单");
            else {
                var coverage=DuelCoverage.inspect(DuelCoverage.differences(base.agent(),run.plan().environment().agent()),request);
                breaches.addAll(coverage.uncovered());
            }
        }
        if (!breaches.isEmpty()) {
            blockers=new ArrayList<>(blockers);
            blockers.addAll(breaches);
        }
        boolean reviewable=false;
        String advice;
        // 按顺序返回首个阻断原因。即使全题通过，也要验证当前构建、判分版本和项目保护范围。
        if (!"DONE".equals(detail.run().status()) || rows.size()!=planned) advice="未完整执行";
        else if (run.plan().environment()!=null && "aics-criteria-v1/aics-metrics-v1".equals(run.plan().environment().policy()))
            advice="客服离线基线 · 不作为发布复核候选";
        else if (run.plan().comparison()!=null) advice="双版本分析专用 · 不作为发布复核候选";
        else if (counts.containsKey("FAIL")) advice="阻断 · 存在失败";
        else if (rows.stream().anyMatch(t->!decided(t) || t.result().trace()==null)) advice="阻断 · 证据不足";
        else if (!"REGRESSION".equals(scope) || !request.sourceTrials().isEmpty()) advice="仅供分析 · 非回归全量";
        else if (request.items().stream().anyMatch(i->!standards.approved(i,false))) advice="阻断 · 标准已失效";
        else if (rows.stream().anyMatch(t->t.result().trace().replayed())) advice="阻断 · 含回放试次";
        else if (request.versionId()==null && (!run.plan().build().equals(runs.target().build()) || run.plan().agentPort()!=runs.target().agentPort()))
            advice="阻断 · 当前靶场已变化";
        else if (rows.stream().anyMatch(t->!run.plan().accepts(t.result().trace())))
            advice="阻断 · 未取得匹配的隔离环境与构建回执";
        else if (!run.plan().grader().equals(request.items().stream().anyMatch(i->i.spec().gold()!=null)
                ? planner.judgeVersion():runs.target().grader())) advice="阻断 · 判分策略已变化";
        else if (!planner.current(run.plan())) advice="阻断 · 运行配置已变化或无法验签";
        else if (!project.covers(request.items())) advice="阻断 · 缺少项目保护项或修订过旧";
        else if (!project.current(run.id())) advice="阻断 · 有更新批次、保护变更或复发，请重跑项目全量";
        else if (!breaches.isEmpty()) advice="阻断 · "+String.join("，",breaches);
        else if (!blockers.isEmpty()) advice="阻断 · 尚有 "+blockers.size()+" 个问题未完成复验与全量回归";
        else if (opinion!=null) advice="HOLD".equals(opinion.decision())?"阻断 · 复核退回":"待观察 · 目标及业务回执仍需核验";
        else {
            reviewable=true;
            advice="全量规则通过 · 待人工复核目标及业务证据";
        }
        return new Report(detail,lineage.list(id.toString()),scope,advice,counts,metrics,
                times.isEmpty()?null:times.get((int)Math.ceil(times.size()*.95)-1),times.size(),reviewable,opinion,measures,
                timing(run.id()),judgments,project.protectedItems().stream().map(Workflow.Ref::of).toList(),evidence(rows),blockers,billing);
    }

    /**
     * 提取试次首次评分的模型评审，无评审时为空。
     *
     * <p>仅读取初次判分中的模型评审，文本判分和未完成试次可能为空。</p>
     *
     * @param r 待统计的试次明细
     * @return 试次首次评分的模型评审，无评审时为空
     */
    private static Review review(TrialDetail r) {
        return r.result()==null ? null : r.result().review();
    }

    /**
     * 按指定函数计算含分子、分母和排除项的指标。
     *
     * <p>评分函数返回空值时列入排除清单，零分仍计入分母。</p>
     *
     * @param name 指标名称
     * @param rows 用于统计的试次明细
     * @param score 将试次映射为分数的函数，空值表示排除
     * @return 含分子、分母和排除项的指标
     */
    private static Metric metric(String name,List<TrialDetail> rows,Function<TrialDetail,Integer> score) {
        int n=0,d=0;
        List<String> excluded=new ArrayList<>();
        for (var r:rows) {
            Integer value=score.apply(r);
            if (value==null) excluded.add(r.id());
            else { n+=value; d++; }
        }
        return new Metric(name,n,d,excluded);
    }

    /**
     * 判断试次是否已有明确通过或失败结论。
     *
     * <p>只有明确通过或失败的试次进入可判样本。</p>
     *
     * @param r 待统计的试次明细
     * @return 试次是否已有明确通过或失败结论
     */
    private static boolean decided(TrialDetail r) {
        return Set.of("PASS","FAIL").contains(result(r));
    }
    /**
     * 读取评分结论，未判分时返回执行状态。
     *
     * <p>优先使用评分结论，尚无结果时展示执行状态。</p>
     *
     * @param r 待统计的试次明细
     * @return 评分结论，未判分时返回执行状态
     */
    private static String result(TrialDetail r) {
        return r.result()==null?r.status():r.result().verdict();
    }

    /**
     * 比较两个批次逐项对齐的试次变化。
     *
     * @param before 前一批次编号
     * @param after 后一批次编号
     * @return 两个批次逐项对齐的试次变化
     */
    public List<Pair> compare(UUID before, UUID after) {
        return pair(runs.detail(before),lineage.list(before.toString()),
                runs.detail(after),lineage.list(after.toString()));
    }

    /**
     * 按来源或修订位置生成两组试次的配对结果。
     *
     * <p>两批存在共同根试次时按根编号对齐，否则按题号、修订和重复序号对齐。无共同来源的独立重复执行只并排展示，不判断恢复或新增失败。</p>
     *
     * @param a 前一批次明细
     * @param sa 前一批次的试次来源
     * @param b 后一批次明细
     * @param sb 后一批次的试次来源
     * @return 两组试次的配对结果
     */
    public static List<Pair> pair(RunDetail a,List<Lineage> sa,RunDetail b,List<Lineage> sb) {
        // 仅共同谱系使用根试次。任一方有父链并不意味着两侧同源。
        var roots=sa.stream().map(Lineage::root).collect(Collectors.toSet());
        // 只要存在共同根试次，就按来源对齐。其余位置保留为单侧缺失，不能再拿同题的另一次执行补位。
        boolean byRoot = sb.stream().anyMatch(s->roots.contains(s.root()));
        var left=index(a,sa,byRoot);
        var right=index(b,sb,byRoot);
        // 两批独立重复实验的第几次执行没有天然对应关系，不能据此推断一次恢复或回退。
        boolean unpairedRepeats = !byRoot && !a.run().id().equals(b.run().id()) &&
                (a.run().plan().request().repeats()>1 || b.run().plan().request().repeats()>1);
        // 环境按对象相等判断，两个旧计划都没有快照也视作相同。普通对比还要匹配判分版本和端口，不单独校验执行签名。
        boolean aligned=Objects.equals(a.run().plan().environment(),b.run().plan().environment());
        boolean comparable = aligned && !unpairedRepeats && a.run().plan().grader().equals(b.run().plan().grader())
                && a.run().plan().agentPort()==b.run().plan().agentPort();
        var keys = new LinkedHashSet<>(left.keySet());
        keys.addAll(right.keySet());
        return keys.stream().map(k->{
            var x=left.get(k);
            var y=right.get(k);
            String change="不可比";
            if (comparable && x!=null && y!=null && x.item().equals(y.item()) && decided(x) && decided(y)) {
                change = result(x).equals(result(y)) ? "稳定"+("PASS".equals(result(y))?"通过":"失败")
                        : "PASS".equals(result(y))?"恢复":"新增失败";
            }
            String reason=!"不可比".equals(change) ? "" :
                    x==null || y==null ? "另一侧无相同成员、修订或槽位" :
                    !aligned ? "环境或策略快照不同" : unpairedRepeats ? "独立重复未预先配对" : !comparable ? "裁判版本或目标端口不同" :
                    !x.item().equals(y.item()) ? "输入或判据不同" : "缺少可判结果";
            return new Pair(k,x==null?null:x.id(),y==null?null:y.id(),change,reason);
        }).toList();
    }

    /**
     * 建立按来源或题目位置查找试次的索引。
     *
     * <p>以根试次或题号、修订、重复序号组合为键。缺少题号时只能用根试次，来源错序或键重复时拒绝比较。</p>
     *
     * @param detail 批次计划及执行明细
     * @param slots 试次与根试次的对应关系
     * @param byRoot 是否按根试次对齐
     * @return 按来源或题目位置查找试次的索引
     * @throws com.ai.aqp.exception.EvaluationException 来源记录数量或次序与试次不符，或配对键重复时
     */
    private static Map<String,TrialDetail> index(RunDetail detail,List<Lineage> slots,boolean byRoot) {
        var rows=detail.trials();
        if (slots.size()!=rows.size()) throw conflict("试次来源不完整");
        Map<String,TrialDetail> index=new LinkedHashMap<>();
        for (int i=0;i<rows.size();i++) {
            var row=rows.get(i);
            var slot=slots.get(i);
            String key=byRoot||row.item().caseId()==null ? slot.root()
                    : row.item().caseId()+"/"+row.item().revision()+"/"+slot.ordinal();
            if (!row.id().equals(slot.trialId()) || index.putIfAbsent(key,row)!=null)
                throw conflict("槽位重复或顺序不一致，拒绝覆盖比较结果");
        }
        return index;
    }
}
