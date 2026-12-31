package com.ai.aqp.service.impl;

import static com.ai.aqp.exception.EvaluationException.*;

import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.config.JudgeProperties;
import com.ai.aqp.dto.*;
import com.ai.aqp.exception.EvaluationException;
import com.ai.aqp.repository.QualityRepository;
import com.ai.aqp.repository.QualityRepository.Link;
import com.ai.aqp.service.*;
import com.ai.aqp.runner.QualityWorker;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 汇总在线质检结果、更新抽样策略，将确认的问题转为金标并发起验证。
 *
 * <p>样本、金标与首轮复测使用同一控制库事务，失败时不留下孤立的转正记录。</p>
 */
@Service
@RequiredArgsConstructor
public class QualityServiceImpl implements QualityService {
    private final com.ai.aqp.client.TargetFleet fleet;
    private final QualityRepository repository;
    private final AssetService assets;
    private final RunService runs;
    private final JudgeProperties judge;
    private final QualityWorker worker;
    private final IssueService issues;

    /**
     * 在同一数据库快照读取当前策略、历史版本和指定版本的分组指标，附上同步状态和可选的近期样本。
     *
     * @param version 质检策略版本号
     * @param samples 是否附带样本明细
     * @return 策略、分组指标与可选的质检样本
     * @param turn 人工队列跳转时指定的在线轮次
     * @param page 从零开始的页码
     * @param status 样本状态或差评
     * @param from 起始毫秒
     * @param until 截止毫秒，不包含
     */
    @Override
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> dashboard(Long version, boolean samples,int page,String status,long from,long until,UUID turn) {
        var p = repository.current();
        if(page<0 || page>1000000 || from<0 || until<=from || status.length()>16) throw invalid("查询条件无效");
        var rows=samples?repository.observations(turn==null?null:turn.toString(),page,status,from,until):List.<QualityRepository.Observation>of();
        // 版本参数只筛选指标。策略始终取当前版本，样本按时间取最近记录，可能跨版本。
        return Map.of("policy",p,"history",repository.history(),"health",worker.health(),
                "metrics",repository.metrics(version==null ? p.version() : version),
                "samples",rows.stream().limit(25).toList(),"page",page,"more",rows.size()>25);
    }

    /**
     * 查询原始来源与复测的关联，未关联时为空。
     *
     * @param id 样本来源或验证批次编号
     * @return 原始来源与复测的关联，未关联时为空
     */
    @Override
    public Optional<Link> link(UUID id) { return repository.link(id.toString()); }

    /**
     * 重试裁判异常的样本。
     *
     * <p>仅重试裁判错误，不重新请求客服 Agent。</p>
     *
     * @param id 待重试样本的轮次编号
     * @return 是否成功重新入队
     * @throws com.ai.aqp.exception.EvaluationException 当前目标未配置线上质检通道
     */
    @Override
    public boolean retry(UUID id) {
        worker.requireExchange();
        return repository.retry(id.toString());
    }


    /**
     * 保存并返回新版本质检策略。
     *
     * <p>校验抽检条件和实验差异，版本冲突时拒绝覆盖他人修改。</p>
     *
     * @param p 拟保存的抽样与检索策略
     * @return 新版本质检策略
     * @throws com.ai.aqp.exception.EvaluationException 未接入线上交换通道、开启实验但两组配置相同，或版本已被其他操作更新时
     */
    @Override
    public ReviewPolicy change(ReviewPolicy p) {
        worker.requireExchange();
        if (p.sample()!=0) throw invalid("请在抽检策略中管理比例");
        long now=System.currentTimeMillis();
        var current=repository.current();
        if(p.enabled() && current.enabled()) throw conflict("已有实验正在运行，请先停止");
        if(p.enabled() && (p.expiresAt()==null || p.expiresAt()<=now || p.expiresAt()>now+90L*86400000))
            throw invalid("实验截止时间须在未来九十天内");
        if((p.enabled() || current.enabled()) && !Objects.equals(current.baseline(),p.baseline()))
            throw invalid("启动和停止实验时必须保留实验前默认参数");
        if (p.enabled() && p.a().equals(p.b())) throw invalid("实验组与对照组至少要有一个参数不同");
        if (p.version()!=current.version()) throw conflict("配置已更新，请刷新核对");
        var next = new ReviewPolicy(p.version()+1,p.sample(),p.enabled(),p.ratio(),p.salt(),p.a(),p.b(),p.baseline(),p.enabled()?p.expiresAt():null);
        try {
            // 读取当前版本后仍可能有人抢先保存，下一版本的唯一键冲突按并发修改处理。
            repository.append(next);
        } catch (DuplicateKeyException e) {
            throw conflict("另一位操作者已保存配置，请刷新");
        }
        return next;
    }

    /** 到期追加停止版本，Agent 也按相同截止时间独立拒绝分流。并发手动停止以先提交者为准。 */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=2000)
    public void expire(){
        var p=repository.current();
        if(p.enabled() && (p.expiresAt()==null || p.expiresAt()<=System.currentTimeMillis())){
            try {repository.append(new ReviewPolicy(p.version()+1,0,false,p.ratio(),p.salt(),p.a(),p.b(),p.baseline(),null));}
            catch(DuplicateKeyException alreadyStopped){ /* 另一个实例已经创建后继版本。 */ }
        }
    }

    /**
     * 导入业务金标用例。
     *
     * <p>同一题复用首修订，绝不覆盖用户后续编辑。</p>
     *
     * @return 业务金标用例
     */
    @Override
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public List<CaseItem> importGold() {
        try {
            String raw = new ClassPathResource("customer-gold.json").getContentAsString(StandardCharsets.UTF_8);
            return Arrays.stream(PlanCodec.decode(raw, CaseSpec[].class)).map(spec -> {
                UUID key = UUID.nameUUIDFromBytes(("customer-v1/" + spec.question()).getBytes(StandardCharsets.UTF_8));
                return assets.save(new CaseItem(null,0,spec),key);
            }).toList();
        } catch (IOException e) {
            throw new IllegalStateException("金标资源读取失败",e);
        }
    }

    /**
     * 将问题转为用例并发起首次验证。
     *
     * <p>将同一来源的重复提交映射回首次验证批次，内容有变化时拒绝复用。</p>
     *
     * @param input 将问题样本转入题库的请求
     * @return 验证批次回执
     * @throws com.ai.aqp.exception.EvaluationException 同一来源已按不同依据转正，或相同问题已存在转正记录时
     */
    @Override
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public RunReceipt promote(Promotion input) {
        String sourceId = input.sourceId().toString();
        var existing = repository.link(sourceId);
        // 转正可能已经提交但响应丢失。先对照原始归因和金标，内容一致才复用首次验证批次。
        if (existing.isPresent()) {
            var link = existing.get();
            var prior = runs.detail(UUID.fromString(link.runId())).trials().getFirst();
            if (!sourceId.equals(link.sourceId()) || !input.origin().equals(link.origin())
                    || !input.cause().equals(link.cause()) || !input.reason().equals(link.reason())
                    || !repository.sameContext(input) || !input.gold().equals(prior.item().spec().gold())) throw conflict("该记录已转正，请查看验证记录");
            return new RunReceipt(link.runId());
        }
        CaseSpec spec = source(input);
        fleet.prepareManifests();
        String key = questionKey(spec.question());
        // 题号按规范化问题生成，验证批次按样本来源去重。转正关系和问题单与批次在同一事务写入。
        UUID caseId = UUID.nameUUIDFromBytes(("promotion/" + key).getBytes(StandardCharsets.UTF_8));
        var item = assets.save(new CaseItem(null,0,spec),caseId);
        var req = new RunRequest(List.of(item),1,null,List.of(),null);
        var preview = runs.preview(req);
        var receipt = runs.submit(new RunSubmission(req,preview.planDigest()),input.sourceId());
        try {
            repository.promote(new Link(sourceId,input.origin(),input.cause(),input.reason(),caseId.toString(),
                    receipt.runId(),null),key,input);
        } catch (DuplicateKeyException e) {
            throw conflict("同一问题已转正，请在金标库查看");
        }
        issues.promoted(input,item,receipt.runId());
        return receipt;
    }

    /**
     * 提取来源问题及保留的判分规则。
     *
     * <p>离线来源沿用原题文本规则、上下文和扩展判据。在线来源仅取问题正文，两类来源均使用本次提交的金标。</p>
     *
     * @param input 将问题样本转入题库的请求
     * @return 来源问题及保留的判分规则
     * @throws com.ai.aqp.exception.EvaluationException 来源不存在、离线试次没有结果或已通过，或在线样本没有失败、预警及负面反馈时
     */
    private CaseSpec source(Promotion input) {
        if (input.origin().equals("trial")) {
            var trial = runs.evidence(input.sourceId());
            if (trial.result()==null || "PASS".equals(trial.result().verdict())) throw invalid("仅处理未通过的执行");
            var prior = trial.item().spec();
            return new CaseSpec(prior.question(),prior.must(),prior.forbid(),input.gold(),prior.context(),prior.criteria());
        }
        var row = repository.observations(input.sourceId().toString()).stream().findFirst()
                .orElseThrow(EvaluationException::missing);
        var sample = row.sample();
        // 在线样本满足任意一项即可入选，即判分失败或预警、用户标记未解决、评分不高于 2。
        if (!Set.of("FAIL","WARN","INCIDENT").contains(row.status()) && !Boolean.FALSE.equals(sample.resolved())
                && (sample.rating()==null || sample.rating()>2) && !row.humanFailed()) throw invalid("请选择失败、预警或用户差评");
        // 背景和条件变为可独立重放的问题。原回答、失败原因和评价依据绝不进入提问。
        String context=Objects.toString(input.context(),"").strip();
        String pre=Objects.toString(input.precondition(),"").strip();
        String question=(context.isEmpty()?"":"对话背景："+context+"\n")+(pre.isEmpty()?"":"业务条件："+pre+"\n")+sample.question();
        if(question.length()>8000) throw invalid("补充后问题不能超过 8000 字");
        return new CaseSpec(question,List.of(),List.of(),input.gold(),
                new CaseContext(sample.turnId(),pre,null,"线上质检",input.basis(),null),null);
    }

    /**
     * 计算规范化问题的去重键。
     *
     * <p>统一问题大小写和连续空白后生成去重键，防止不同来源重复转正。</p>
     *
     * @param question 用户提交的问题原文
     * @return 规范化问题的去重键
     */
    private String questionKey(String question) {
        try {
            String normalized = question.toLowerCase(Locale.ROOT).replaceAll("(?U)\\s+"," ").strip();
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(normalized.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
