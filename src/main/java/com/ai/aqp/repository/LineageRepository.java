package com.ai.aqp.repository;

import com.ai.aqp.dto.RunRequest;
import com.ai.aqp.dto.Workflow.Lineage;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import static com.ai.aqp.exception.EvaluationException.conflict;

/**
 * 维护试次和原始执行之间的来源关系，供复测和跨批次配对。
 *
 * <p>为每个独立试次保存来源槽位。旧批次缺少记录时以原试次自身为保守边界。</p>
 */
@Repository
@RequiredArgsConstructor
public class LineageRepository {
    private final JdbcTemplate db;

    /**
     * 查询批次中每个试次的来源关系。
     *
     * <p>按批内位置读取来源关系，历史数据缺失时以试次自身作为根。</p>
     *
     * @param runId 评测批次编号
     * @return 批次中每个试次的来源关系
     */
    public List<Lineage> list(String runId) {
        return db.query("""
                SELECT t.trial_id,COALESCE(l.root_id,t.trial_id),l.parent_trial,
                    COALESCE(l.repeat_no,t.position_no)
                FROM aqp_trial t LEFT JOIN aqp_lineage l USING(trial_id)
                WHERE run_id=? ORDER BY position_no
                """,(rs,n)->new Lineage(rs.getString(1),rs.getString(2),rs.getString(3),rs.getInt(4)),runId);
    }

    /**
     * 将子批次中尚未绑定父试次的记录与指定父批次按完整用例和重复序号匹配。调用方负责选择同侧批次。
     *
     * @param child 子批次编号
     * @param parent 父批次编号
     */
    public void inheritMatching(String child,String parent) {
        // 同一实验重跑时用完整用例内容和重复序号对齐两批试次，已有直接父试次的记录保持不变。
        db.update("""
                UPDATE aqp_lineage c JOIN aqp_trial t ON t.trial_id=c.trial_id
                JOIN aqp_trial source ON source.run_id=? AND source.spec=t.spec
                JOIN aqp_lineage prior ON prior.trial_id=source.trial_id AND prior.repeat_no=c.repeat_no
                SET c.root_id=prior.root_id,c.parent_trial=prior.trial_id
                WHERE t.run_id=? AND c.parent_trial IS NULL
                """,parent,child);
    }

    /**
     * 将新试次关联到指定的父试次，继承根试次编号和题内重复序号。
     *
     * <p>仅供事务内的新建试次使用，一次归因保留所选的确切原试次。</p>
     *
     * @param child 尚未绑定父试次的新试次编号
     * @param parent 作为本次复验证据来源的原试次编号
     * @throws com.ai.aqp.exception.EvaluationException 子试次未登记来源、父试次不存在或子试次已经绑定父试次时
     */
    public void inherit(String child,String parent) {
        // 父试次没有历史来源记录时以自身为根，用原执行位置补齐序号。条件更新保证不会改挂已有父链。
        int changed=db.update("""
                UPDATE aqp_lineage c JOIN aqp_trial t ON t.trial_id=?
                LEFT JOIN aqp_lineage p ON p.trial_id=t.trial_id
                SET c.root_id=COALESCE(p.root_id,t.trial_id),c.parent_trial=t.trial_id,
                    c.repeat_no=COALESCE(p.repeat_no,t.position_no)
                WHERE c.trial_id=? AND c.parent_trial IS NULL
                """,parent,child);
        if (changed!=1) throw conflict("试次父链发生变化");
    }

    /**
     * 查询试次所属的批次编号。
     *
     * <p>按试次定位所属批次，找不到时报告资源不存在。</p>
     *
     * @param trialId 评测试次编号
     * @return 试次所属的批次编号
     */
    public String runOf(UUID trialId) {
        return db.queryForList("SELECT run_id FROM aqp_trial WHERE trial_id=?",String.class,trialId.toString())
                .stream().findFirst().orElseThrow(com.ai.aqp.exception.EvaluationException::missing);
    }

    /**
     * 根据提交时的复测范围建立试次来源关系。
     *
     * <p>与任务入队共用事务。整批重跑继承原顺序，子集严格按源 ID 取父槽，不能重置为 1。</p>
     *
     * @param runId 评测批次编号
     * @param request 批次用例、重复次数和来源信息
     * @throws com.ai.aqp.exception.EvaluationException 部分复测指定的来源试次不属于父批次时
     */
    public void bind(String runId, RunRequest request) {
        List<Lineage> children = list(runId);
        List<Lineage> parents = request.parentId()==null ? List.of() : list(request.parentId().toString());
        var index = new HashMap<String,Lineage>();
        for (Lineage row : parents) index.put(row.trialId(),row);
        List<Object[]> params = new ArrayList<>();
        for (int i=0;i<children.size();i++) {
            String child = children.get(i).trialId();
            Lineage parent = null;
            if (request.parentId()!=null) {
                // 整批重跑按原位置继承。部分复测会压缩队列位置，必须用用户选中的试次编号找回原重复序号。
                parent = request.sourceTrials().isEmpty() ? parents.get(i) :
                        index.get(request.sourceTrials().get(i).toString());
                if (parent==null) throw conflict("父试次不存在");
            }
            params.add(new Object[]{child,parent==null?child:parent.root(),
                    parent==null?null:parent.trialId(),parent==null?i%request.repeats()+1:parent.ordinal()});
        }
        db.batchUpdate("INSERT INTO aqp_lineage(trial_id,root_id,parent_trial,repeat_no) VALUES(?,?,?,?)",params);
    }
}
