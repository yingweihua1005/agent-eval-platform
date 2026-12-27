package com.ai.aqp.service.impl;

import com.ai.aqp.dto.Workflow.*;
import com.ai.aqp.repository.StandardRepository;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ai.aqp.exception.EvaluationException.*;

/** 独立复核只对当前批次的离线证据留意见。未取得权威回执，不签发发布凭证。 */
@Service
@RequiredArgsConstructor
public class ReportReviewService {
    private final JdbcTemplate db;
    private final ReportService reports;
    private final com.ai.aqp.repository.ProjectRepository project;
    private final StandardRepository standards;

    /** 在项目锁内重算复核资格，校验计划摘要和审批状态后只允许写入一次意见。 */
    @Transactional
    public void record(ReportDecision input, String actor) {
        if (!"reviewer".equals(actor)) throw invalid("仅独立审核人可复核");
        project.lock();
        var report=reports.report(input.runId());
        var run=report.detail().run();
        if (!report.reviewable() || !run.digest().equals(input.digest()))
            throw conflict("仅允许复核当前构建的有效全量回归报告");
        standards.check(run.plan().request().items(),true);
        try {
            db.update("INSERT INTO aqp_report_review(run_id,digest,actor,decision,reason) VALUES(?,?,?,?,?)",
                    run.id(),run.digest(),actor,input.decision(),input.reason().strip());
        } catch (DuplicateKeyException ex) {
            throw conflict("报告已有复核意见，请刷新");
        }
    }
}
