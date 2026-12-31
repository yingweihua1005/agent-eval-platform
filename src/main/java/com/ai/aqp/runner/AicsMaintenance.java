package com.ai.aqp.runner;

import com.ai.aqp.repository.RunRepository;
import com.ai.aqp.repository.TrialRepository;
import com.ai.aqp.service.RunPlanner;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 跨版本巡检不依赖普通领取器的构建过滤。仅处理客服队首，禁止改写冻结计划。 */
@Component
@RequiredArgsConstructor
public class AicsMaintenance {
    private final JdbcTemplate db;
    private final RunPlanner planner;
    private final RunRepository runs;
    private final TrialRepository trials;

    /** 在领取事务外探测，更新本进程的可用能力，失败仅撤销自己的资格。 */
    @Scheduled(fixedDelay=10000)
    public void heartbeat() {
        if (!planner.aics()) return;
        db.update("DELETE FROM aqp_eval_worker WHERE expires_at<=NOW(3) ORDER BY id LIMIT 100");
        var target=planner.target();
        if (!planner.targetEnabled()) {
            db.update("DELETE FROM aqp_eval_worker WHERE worker_key=?",planner.workerKey());
            return;
        }
        try {
            String raw=planner.customer().manifest();
            var rules=planner.environment(raw,false);
            var gold=planner.environment(raw,true);
            db.update("""
                INSERT INTO aqp_eval_worker(worker_key,agent_port,build_ref,manifest_digest,rule_binding,
                    gold_binding,judge_version,expires_at) VALUES (?,?,?,?,?,?,?,TIMESTAMPADD(SECOND,35,NOW(3)))
                ON DUPLICATE KEY UPDATE manifest_digest=VALUES(manifest_digest),rule_binding=VALUES(rule_binding),
                    gold_binding=VALUES(gold_binding),judge_version=VALUES(judge_version),expires_at=VALUES(expires_at)
                """,planner.workerKey(),target.agentPort(),target.build(),com.ai.aqp.codec.EvaluationWire.digest(raw),
                    rules.binding(),gold.binding(),gold.judge());
        } catch (com.ai.aqp.exception.EvaluationException unavailable) {
            db.update("DELETE FROM aqp_eval_worker WHERE worker_key=?",planner.workerKey());
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("客服目标暂不可用，停止本实例新领取");
        }
    }

    /**
     * 原因变化重新计时，主动暂停或每日预算耗尽不按部署失效处理。
     * @param problem 当前原因
     * @param prior 上次原因
     * @param seconds 连续等待时间
     * @return 是否允许取消剩余未派发题
     */
    static boolean expired(String problem,String prior,long seconds) {
        return problem!=null && problem.equals(prior) && seconds>=1800
                && !"PAUSED".equals(problem) && !"DAILY_BUDGET".equals(problem);
    }

    /** 批量销毁已完成的原答，不因重判或重复查询延长保留时间。 */
    @Scheduled(fixedDelay=60000)
    public void purge() {
        db.update("""
            UPDATE aqp_agent_binding SET verification_state='EXPIRED'
            WHERE verification_state='VERIFIED' AND expires_at<=UTC_TIMESTAMP(3)
            ORDER BY expires_at,id LIMIT 100
            """);
        db.update("""
                UPDATE aqp_execution_attempt SET reply=NULL
                WHERE proof_until<=UTC_TIMESTAMP(3) AND reply IS NOT NULL AND finished_at IS NOT NULL
                ORDER BY proof_until,id LIMIT 100
                """);
    }

    /** 每轮锁定候选批次后判断当前工作进程可达性，不在数据库事务内发起 HTTP。 */
    @Scheduled(fixedDelay=30000)
    @Transactional
    public void inspect() {
        if (!planner.aics()) return;
        boolean budget=Boolean.TRUE.equals(db.queryForObject("""
            SELECT daily_agent>(SELECT COUNT(*) FROM aqp_execution_attempt WHERE agent_at>=CURRENT_DATE)
            FROM aqp_project
            """,Boolean.class));
        var rows=db.queryForList("""
            SELECT r.run_id,r.eval_block_reason,
                   CASE WHEN NOT EXISTS(SELECT 1 FROM aqp_eval_target t WHERE t.port=r.plan->>'$.agentPort' AND t.enabled=1)
                           THEN 'PAUSED'
                        WHEN NOT EXISTS(SELECT 1 FROM aqp_eval_worker w WHERE w.agent_port=r.plan->>'$.agentPort'
                           AND w.expires_at>NOW(3)) THEN 'WAITING_TARGET'
                        WHEN NOT EXISTS(SELECT 1 FROM aqp_eval_worker w WHERE
            """+RunRepository.WORKER_MATCH+"""
                        ) THEN 'VERSION_DRIFT' ELSE NULL END AS problem,
                   TIMESTAMPDIFF(SECOND,r.eval_blocked_at,NOW(3)) waited
            FROM aqp_run r WHERE r.status IN ('QUEUED','RUNNING')
              AND (r.eval_check_at IS NULL OR r.eval_check_at<=NOW(3))
              AND r.plan->>'$.environment.policy'='aics-criteria-v1/aics-metrics-v1'
              AND EXISTS (SELECT 1 FROM aqp_trial t WHERE t.run_id=r.run_id AND t.status='QUEUED')
              AND NOT EXISTS (SELECT 1 FROM aqp_trial t WHERE t.run_id=r.run_id AND t.status='RUNNING')
            ORDER BY r.eval_check_at,r.id LIMIT 100 FOR UPDATE SKIP LOCKED
            """);
        for (var row : rows) {
            String run=row.get("run_id").toString();
            String prior=(String)row.get("eval_block_reason");
            String problem=budget?(String)row.get("problem"):"DAILY_BUDGET";
            boolean expired=expired(problem,prior,row.get("waited") instanceof Number age?age.longValue():0L);
            db.update("""
                UPDATE aqp_run SET eval_check_at=TIMESTAMPADD(SECOND,30,NOW(3)),
                eval_blocked_at=IF(? IS NULL,NULL,IF(eval_block_reason=?,COALESCE(eval_blocked_at,NOW(3)),NOW(3))),
                eval_block_reason=? WHERE run_id=?
                """,problem,problem,expired?"EXPIRED_"+problem:problem,run);
            if (expired && runs.beginCancel(run)) {
                trials.cancelQueued(run);
                runs.closeIfIdle(run,true);
            }
        }
    }
}
