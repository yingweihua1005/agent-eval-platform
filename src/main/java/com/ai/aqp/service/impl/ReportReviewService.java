package com.ai.aqp.service.impl;

import com.ai.aqp.security.Member;
import com.ai.aqp.dto.Workflow.*;
import com.ai.aqp.repository.StandardRepository;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ai.aqp.exception.EvaluationException.*;

/**
 * 核对批次报告的摘要与复核资格，记录审核员意见。
 *
 * <p>独立复核只对当前批次的离线证据留意见。未取得权威回执，不签发发布凭证。</p>
 */
@Service
@RequiredArgsConstructor
public class ReportReviewService {
    private final com.ai.aqp.client.TargetFleet fleet;
    private final JdbcTemplate db;
    private final ReportService reports;
    private final com.ai.aqp.repository.ProjectRepository project;
    private final StandardRepository standards;

    /**
     * 核验报告内容后保存独立复核意见。
     *
     * <p>在项目锁内重算复核资格，校验计划摘要和审批状态后只允许写入一次意见。</p>
     *
     * @param input 针对指定报告的复核请求
     * @param member 执行操作的认证账号
     * @throws com.ai.aqp.exception.EvaluationException 操作者无独立复核资格、报告已失效或已有复核意见时
     */
    @Transactional
    public void record(ReportDecision input, Member member) {
        String actor=member.name();
        if (!member.reviewer()) throw invalid("仅独立审核人可复核");
        fleet.prepareManifests();
        project.lock();
        // 即使提交人后来转为审核员，仍不能复核本人发起的批次。
        if (db.queryForObject("SELECT COUNT(*) FROM aqp_run WHERE run_id=? AND created_by=?",Integer.class,
                input.runId().toString(),actor)>0) throw conflict("不得复核本人发起的批次");
        var report=reports.report(input.runId());
        var run=report.detail().run();
        if (!report.reviewable() || !run.digest().equals(input.digest()))
            throw conflict("仅允许复核当前构建的有效全量回归报告");
        // 重新计算报告后再对审批记录加共享锁，避免保存意见前有修订被撤销。
        standards.check(run.plan().request().items(),true);
        try {
            db.update("INSERT INTO aqp_report_review(run_id,digest,actor,decision,reason) VALUES(?,?,?,?,?)",
                    run.id(),run.digest(),actor,input.decision(),input.reason().strip());
        } catch (DuplicateKeyException ex) {
            throw conflict("报告已有复核意见，请刷新");
        }
    }
}
