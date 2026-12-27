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

/** 样本、金标与首轮复测使用同一控制库事务，失败时不留下孤立的转正记录。 */
@Service
@RequiredArgsConstructor
public class QualityServiceImpl implements QualityService {
    private final QualityRepository repository;
    private final AssetService assets;
    private final RunService runs;
    private final JudgeProperties judge;
    private final QualityWorker worker;
    private final IssueService issues;

    /** 在同一数据库快照读取策略、指标和可选样本，省略版本时使用当前版本。 */
    @Override
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> dashboard(Long version, boolean samples) {
        var p = repository.current();
        return Map.of("policy",p,"history",repository.history(),"health",worker.health(),
                "metrics",repository.metrics(version==null ? p.version() : version),
                "samples",samples ? repository.observations(null) : List.of());
    }

    /** 按样本或验证批次查找转正来源。 */
    @Override
    public Optional<Link> link(UUID id) { return repository.link(id.toString()); }

    /** 仅重试裁判错误，不重新请求客服 Agent。 */
    @Override
    public boolean retry(UUID id) { return repository.retry(id.toString()); }


    /** 校验抽检条件和实验差异，版本冲突时拒绝覆盖他人修改。 */
    @Override
    public ReviewPolicy change(ReviewPolicy p) {
        if (p.sample()>0 && !judge.ready()) throw invalid("请先在服务端配置裁判模型");
        if (p.enabled() && p.a().equals(p.b())) throw invalid("实验组与对照组至少要有一个参数不同");
        if (p.version()!=repository.current().version()) throw conflict("配置已更新，请刷新核对");
        var next = new ReviewPolicy(p.version()+1,p.sample(),p.enabled(),p.ratio(),p.salt(),p.a(),p.b(),p.baseline());
        try {
            repository.append(next);
        } catch (DuplicateKeyException e) {
            throw conflict("另一位操作者已保存配置，请刷新");
        }
        return next;
    }

    /** 导入客服项目的原始业务金标。同一题复用首修订，绝不覆盖用户后续编辑。 */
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

    /** 将同一来源的重复提交映射回首次验证批次，内容有变化时拒绝复用。 */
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
                    || !input.gold().equals(prior.item().spec().gold())) throw conflict("该记录已转正，请查看验证记录");
            return new RunReceipt(link.runId());
        }
        CaseSpec spec = source(input);
        String key = questionKey(spec.question());
        UUID caseId = UUID.nameUUIDFromBytes(("promotion/" + key).getBytes(StandardCharsets.UTF_8));
        var item = assets.save(new CaseItem(null,0,spec),caseId);
        var req = new RunRequest(List.of(item),1,null,List.of(),null);
        var preview = runs.preview(req);
        var receipt = runs.submit(new RunSubmission(req,preview.planDigest()),input.sourceId());
        try {
            repository.promote(new Link(sourceId,input.origin(),input.cause(),input.reason(),caseId.toString(),
                    receipt.runId(),null),key);
        } catch (DuplicateKeyException e) {
            throw conflict("同一问题已转正，请在金标库查看");
        }
        issues.promoted(input,item,receipt.runId());
        return receipt;
    }

    /** 从原始试次或在线差评提取问题，离线来源还保留既有文本约束。 */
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
        if (!Set.of("FAIL","WARN").contains(row.status()) && !Boolean.FALSE.equals(sample.resolved())
                && (sample.rating()==null || sample.rating()>2)) throw invalid("请选择失败、预警或用户差评");
        return new CaseSpec(sample.question(),List.of(),List.of(),input.gold());
    }

    /** 统一问题大小写和连续空白后生成去重键，防止不同来源重复转正。 */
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
