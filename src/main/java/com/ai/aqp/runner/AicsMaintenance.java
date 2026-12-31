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

    /** 批量销毁已完成的原答，不因重判或重复查询延长保留时间。 */
    @Scheduled(fixedDelay=60000)
    public void purge() {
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
        var target=planner.target();
        String judge=planner.judgeVersion();
        var rows=db.queryForList("""
            SELECT r.run_id,r.plan->>'$.build' build,r.plan->>'$.agentPort' port,r.plan->>'$.grader' grader,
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
            String problem=!target.build().equals(row.get("build"))?"VERSION_DRIFT":
                    !Integer.toString(target.agentPort()).equals(row.get("port"))?"WAITING_TARGET":
                    !target.grader().equals(row.get("grader")) && !judge.equals(row.get("grader"))?"GRADER_CHANGED":null;
            // 滚动升级期间仍可由其他匹配的副本领取，领取时清除本次阻塞时钟。
            boolean expired=problem!=null && row.get("waited") instanceof Number age && age.longValue()>=1800;
            db.update("""
                UPDATE aqp_run SET eval_check_at=TIMESTAMPADD(SECOND,30,NOW(3)),
                eval_blocked_at=IF(? IS NULL,NULL,COALESCE(eval_blocked_at,NOW(3))),
                eval_block_reason=? WHERE run_id=?
                """,problem,expired?"EXPIRED_"+problem:problem,run);
            if (expired && runs.beginCancel(run)) {
                trials.cancelQueued(run);
                runs.closeIfIdle(run,true);
            }
        }
    }
}
