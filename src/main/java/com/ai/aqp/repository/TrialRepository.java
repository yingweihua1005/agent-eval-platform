package com.ai.aqp.repository;

import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.CaseItem;
import com.ai.aqp.dto.RunRequest;
import com.ai.aqp.dto.TrialDetail;
import com.ai.aqp.dto.TrialResult;
import com.ai.aqp.entity.EvaluationTrial;
import com.ai.aqp.mapper.EvaluationTrialMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import java.util.Map;
import java.util.Set;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 管理试次队列，负责入队、领取、结果写回和失联查询。
 *
 * <p>执行明细仓储，所有状态变更必须由服务在持有批次锁时调用。</p>
 */
@Repository
@RequiredArgsConstructor
public class TrialRepository extends BaseRepository<EvaluationTrial> {

    private final EvaluationTrialMapper mapper;
    private final RunRepository runs;
    private final JdbcTemplate db;

    /**
     * 获取试次表映射器。
     *
     * @return 试次表映射器
     */
    @Override
    protected EvaluationTrialMapper mapper() {
        return mapper;
    }

    /**
     * 按用例顺序和重复次数创建待执行试次。
     *
     * <p>先按题目再按重复次数展开，确保历史对比位置稳定。</p>
     *
     * @param runId 评测批次编号
     * @param request 批次用例、重复次数和来源信息
     */
    public void enqueue(String runId, RunRequest request) {
        var rows = new ArrayList<Object[]>();
        for (CaseItem item : request.items()) {
            String spec = PlanCodec.encode(item);
            for (int i = 0; i < request.repeats(); i++) {
                rows.add(new Object[]{UUID.randomUUID().toString(), runId, rows.size() + 1, spec, rows.size()/request.partSize()+1});
            }
        }
        // 位置和分段号均从 1 开始。按相同容量分批插入，同一题的重复执行不会跨段。
        for (int i=0;i<rows.size();i+=request.partSize()) {
            db.batchUpdate("""
                    INSERT INTO aqp_trial(trial_id,run_id,position_no,spec,part_no,status) VALUES(?,?,?,?,?,'QUEUED')
                    """,rows.subList(i,Math.min(i+request.partSize(),rows.size())));
        }
    }

    /**
     * 查询批次下的有序试次明细。
     *
     * @param runId 评测批次编号
     * @return 批次下的有序试次明细
     */
    public List<TrialDetail> list(String runId) {
        return mapper.selectList(new LambdaQueryWrapper<EvaluationTrial>()
                .eq(EvaluationTrial::getRunId, runId).orderByAsc(EvaluationTrial::getPositionNo))
                .stream().map(this::detail).toList();
    }

    /**
     * 读取指定试次，未找到时为空。
     *
     * @param id 评测试次编号
     * @return 指定试次，未找到时为空
     */
    public Optional<TrialDetail> find(UUID id) {
        return Optional.ofNullable(getById(id.toString())).filter(row -> runs.visible(row.getRunId())).map(this::detail);
    }

    /**
     * 将试次记录还原为含用例和结果的试次明细。
     *
     * <p>还原执行时的题目和结果，未完成试次保留空结果。</p>
     *
     * @param row 待转换的数据库记录
     * @return 含用例和结果的试次明细
     */
    private TrialDetail detail(EvaluationTrial row) {
        return new TrialDetail(row.getTrialId(), row.getPositionNo(),
                PlanCodec.decode(row.getSpec(), CaseItem.class), row.getStatus(), row.getDurationMs(),
                row.getResult() == null ? null : PlanCodec.decode(row.getResult(), TrialResult.class));
    }

    /**
     * 锁定批次内下一个待执行试次，无任务时为空。
     *
     * @param runId 评测批次编号
     * @return 批次内下一个待执行试次，无任务时为空
     */
    public Optional<TrialDetail> lockNext(String runId) {
        return Optional.ofNullable(mapper.selectOne(new LambdaQueryWrapper<EvaluationTrial>()
                .eq(EvaluationTrial::getRunId, runId).eq(EvaluationTrial::getStatus, "QUEUED")
                .orderByAsc(EvaluationTrial::getPositionNo).last("LIMIT 1 FOR UPDATE"))).map(this::detail);
    }

    /**
     * 将已领取试次标为运行中并记录开始时间。
     *
     * <p>使用数据库时钟计算失联时间，避免实例间时钟偏差。</p>
     *
     * @param id 评测试次编号
     */
    public void start(String id) {
        db.update("UPDATE aqp_trial SET status='RUNNING', started_at=NOW(3) WHERE trial_id=?", id);
    }

    /**
     * 取消批次中尚未派发问答的试次。
     *
     * <p>只取消尚未发出的请求。</p>
     *
     * @param runId 评测批次编号
     */
    public void cancelQueued(String runId) {
        // 已领取但仍在预检的任务与派发竞争同一条执行记录。取消先提交时，旧执行器无法取得问答额度。
        db.update("""
                UPDATE aqp_trial t JOIN aqp_execution_attempt a ON a.trial_id=t.trial_id
                SET t.status='CANCELLED',a.stage='CANCELLED',a.finished_at=NOW(3)
                WHERE t.run_id=? AND t.status='RUNNING' AND a.kind='RUN' AND a.stage='CLAIMED'
                """,runId);
        db.update("UPDATE aqp_trial SET status='CANCELLED' WHERE run_id=? AND status='QUEUED'", runId);
    }

    /**
     * 写回试次结论和耗时。
     *
     * <p>真实回包与失联回收竞争时仅允许第一个写入者成功。</p>
     *
     * @param runId 评测批次编号
     * @param id 评测试次编号
     * @param result 待写回的试次判分结果
     * @param elapsed 平台测量的执行耗时（毫秒），失联收尾时为 null
     * @return 是否成功将该试次更新到终态
     */
    public boolean complete(String runId, String id, TrialResult result, Long elapsed) {
        return db.update("""
                UPDATE aqp_trial SET status='DONE',result=?,duration_ms=?,completed_at=NOW(3)
                WHERE run_id=? AND trial_id=? AND status='RUNNING'
                """, PlanCodec.encode(result), elapsed, runId, id) == 1;
    }

    /** 在数据库按批内位置分页，单页只反序列化命中行。纳入状态取自同一版本的指标。
     * @param run 批次编号
     * @param metric 指标定义和统计值
     * @param included 纳入指标的执行编号
     * @param cursor 已过滤的起始位置，从零计
     * @param limit 每页最多一百条
     * @param verdict 精确判定或执行状态，空串不限
     * @param tag 完整标签文本，空串不限
     * @return 总数、执行详情和下一页位置，末页位置为负一
     */
    @org.springframework.transaction.annotation.Transactional(readOnly=true)
    public Map<String,Object> metricPage(UUID run,com.ai.aqp.service.impl.ReportService.Indicator metric,
            Set<String> included,int cursor,int limit,String verdict,String tag){
        String filter="""
                FROM aqp_trial WHERE run_id=?
                AND (?='' OR BINARY COALESCE(result->>'$.verdict',status)=?)
                AND (?='' OR BINARY (spec->>'$.spec.context.tags')=?)
                """;
        var total=db.queryForObject("SELECT COUNT(*) "+filter,Integer.class,run.toString(),verdict,verdict,tag,tag);
        var rows=db.query("SELECT trial_id,position_no,spec,status,duration_ms,result "+filter+" ORDER BY position_no LIMIT ? OFFSET ?",
                (r,n)->{
                    String id=r.getString("trial_id"),body=r.getString("result");
                    var trial=new TrialDetail(id,r.getInt("position_no"),PlanCodec.decode(r.getString("spec"),CaseItem.class),
                        r.getString("status"),r.getObject("duration_ms",Long.class),body==null?null:PlanCodec.decode(body,TrialResult.class));
                    return Map.of("included",included.contains(id),"trial",trial);
                },run.toString(),verdict,verdict,tag,tag,limit,cursor);
        int end=cursor+rows.size();
        return Map.of("metric",metric,"total",total,"next",end<total?end:-1,"items",rows);
    }
}
