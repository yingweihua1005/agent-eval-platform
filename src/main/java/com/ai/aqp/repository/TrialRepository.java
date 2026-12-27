package com.ai.aqp.repository;

import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.CaseItem;
import com.ai.aqp.dto.RunRequest;
import com.ai.aqp.dto.TrialDetail;
import com.ai.aqp.dto.TrialResult;
import com.ai.aqp.entity.EvaluationTrial;
import com.ai.aqp.mapper.EvaluationTrialMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 执行明细仓储，所有状态变更必须由服务在持有批次锁时调用。 */
@Repository
@RequiredArgsConstructor
public class TrialRepository extends BaseRepository<EvaluationTrial> {

    private final EvaluationTrialMapper mapper;
    private final JdbcTemplate db;

    /** 为通用仓储操作提供试次表映射器。 */
    @Override
    protected EvaluationTrialMapper mapper() {
        return mapper;
    }

    /** 先按题目再按重复次数展开，确保历史对比位置稳定。 */
    public void enqueue(String runId, RunRequest request) {
        var rows = new ArrayList<Object[]>();
        for (CaseItem item : request.items()) {
            String spec = PlanCodec.encode(item);
            for (int i = 0; i < request.repeats(); i++) {
                rows.add(new Object[]{UUID.randomUUID().toString(), runId, rows.size() + 1, spec, rows.size()/request.partSize()+1});
            }
        }
        for (int i=0;i<rows.size();i+=request.partSize()) {
            db.batchUpdate("""
                    INSERT INTO aqp_trial(trial_id,run_id,position_no,spec,part_no,status) VALUES(?,?,?,?,?,'QUEUED')
                    """,rows.subList(i,Math.min(i+request.partSize(),rows.size())));
        }
    }

    /** 报告与复测使用相同的执行顺序。 */
    public List<TrialDetail> list(String runId) {
        return mapper.selectList(new LambdaQueryWrapper<EvaluationTrial>()
                .eq(EvaluationTrial::getRunId, runId).orderByAsc(EvaluationTrial::getPositionNo))
                .stream().map(this::detail).toList();
    }

    /** 从原记录读取单次执行的证据。 */
    public Optional<TrialDetail> find(UUID id) {
        return Optional.ofNullable(getById(id.toString())).map(this::detail);
    }

    /** 还原执行时的题目和结果，未完成试次保留空结果。 */
    private TrialDetail detail(EvaluationTrial row) {
        return new TrialDetail(row.getTrialId(), row.getPositionNo(),
                PlanCodec.decode(row.getSpec(), CaseItem.class), row.getStatus(), row.getDurationMs(),
                row.getResult() == null ? null : PlanCodec.decode(row.getResult(), TrialResult.class));
    }

    /** 锁住批次中的第一条排队记录。 */
    public Optional<TrialDetail> lockNext(String runId) {
        return Optional.ofNullable(mapper.selectOne(new LambdaQueryWrapper<EvaluationTrial>()
                .eq(EvaluationTrial::getRunId, runId).eq(EvaluationTrial::getStatus, "QUEUED")
                .orderByAsc(EvaluationTrial::getPositionNo).last("LIMIT 1 FOR UPDATE"))).map(this::detail);
    }

    /** 使用数据库时钟计算失联时间，避免实例间时钟偏差。 */
    public void start(String id) {
        db.update("UPDATE aqp_trial SET status='RUNNING', started_at=NOW(3) WHERE trial_id=?", id);
    }

    /** 只取消尚未发出的请求。 */
    public void cancelQueued(String runId) {
        db.update("UPDATE aqp_trial SET status='CANCELLED' WHERE run_id=? AND status='QUEUED'", runId);
    }

    /** 真实回包与失联回收竞争时仅允许第一个写入者成功。 */
    public boolean complete(String runId, String id, TrialResult result, Long elapsed) {
        return db.update("""
                UPDATE aqp_trial SET status='DONE',result=?,duration_ms=?,completed_at=NOW(3)
                WHERE run_id=? AND trial_id=? AND status='RUNNING'
                """, PlanCodec.encode(result), elapsed, runId, id) == 1;
    }

    /** 返回候选集合，更新时仍须再次核验 RUNNING 状态。 */
    public List<EvaluationTrial> expired() {
        return mapper.selectList(new LambdaQueryWrapper<EvaluationTrial>()
                .select(EvaluationTrial::getTrialId, EvaluationTrial::getRunId)
                .eq(EvaluationTrial::getStatus, "RUNNING")
                .apply("started_at < NOW(3) - INTERVAL 150 SECOND").last("LIMIT 100"));
    }
}
