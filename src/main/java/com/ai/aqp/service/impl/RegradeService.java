package com.ai.aqp.service.impl;

import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.*;
import com.ai.aqp.dto.Workflow.Regrade;
import com.ai.aqp.runner.TrialExecutor;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 复用原始试次的回答和证据再次判分，单独保存每一次重判。
 *
 * <p>独立评分修订仅供分析，绝不改写原试次、原问题状态或发布结论。</p>
 */
@Service
@RequiredArgsConstructor
public class RegradeService {
    private final com.ai.aqp.runner.ExecutionJournal journal;
    private final TrialExecutor worker;
    private final JdbcTemplate db;
    private final com.ai.aqp.service.RunPlanner planner;
    private final com.ai.aqp.repository.RunRepository runs;

    /**
     * 查询批次内追加的重判记录。
     *
     * <p>按提交顺序列出独立评分历史，供报告对照原判。</p>
     *
     * @param run 评测批次编号
     * @return 批次内追加的重判记录
     */
    public List<Regrade> list(String run) {
        return db.query("""
                SELECT g.id,g.trial_id,UNIX_TIMESTAMP(g.created_at)*1000,g.actor,g.result
                FROM aqp_regrade g JOIN aqp_trial t USING(trial_id) WHERE t.run_id=? ORDER BY g.id
                """,(r,n)->new Regrade(r.getLong(1),r.getString(2),java.time.Instant.ofEpochMilli(r.getLong(3)).toString(),
                r.getString(4),PlanCodec.decode(r.getString(5),TrialResult.class)),run);
    }

    /**
     * 复用原始回答与证据追加判分记录。
     *
     * <p>同一操作键只能用于同一试次，重判只追加记录。</p>
     *
     * @param trial 评测试次编号
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @param actor 执行操作的认证账号
     * @throws com.ai.aqp.exception.EvaluationException 编号已绑定其他试次、原答未核实、缺少判据或重判记录已存在时
     */
    public void append(UUID trial,UUID key,String actor) {
        // 唯一键和原试次锁先提交，网络调用在事务结束后进行。崩溃时由执行器接管。
        var run=db.queryForList("SELECT run_id FROM aqp_trial WHERE trial_id=?",String.class,trial.toString());
        if (run.isEmpty()) throw com.ai.aqp.exception.EvaluationException.missing();
        var branch=runs.branch(run.getFirst());
        boolean customer=branch.environment()!=null && "aics-criteria-v1/aics-metrics-v1".equals(branch.environment().policy());
        if (customer!=planner.aics() || customer && (!planner.targetEnabled() || !planner.customer().authorized(branch.environment())))
            throw com.ai.aqp.exception.EvaluationException.conflict("当前授权不允许读取此原件");
        journal.regrade(trial,key,actor).ifPresent(worker::execute);
    }
}
