package com.ai.aqp.repository;

import com.ai.aqp.dto.RunRequest;
import com.ai.aqp.dto.Workflow.Lineage;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import static com.ai.aqp.exception.EvaluationException.conflict;

/** 为每个独立试次保存来源槽位。旧批次缺少记录时以原试次自身为保守边界。 */
@Repository
@RequiredArgsConstructor
public class LineageRepository {
    private final JdbcTemplate db;

    /** 按批内位置读取来源关系，历史数据缺失时以试次自身作为根。 */
    public List<Lineage> list(String runId) {
        return db.query("""
                SELECT t.trial_id,COALESCE(l.root_id,t.trial_id),l.parent_trial,
                    COALESCE(l.repeat_no,t.position_no)
                FROM aqp_trial t LEFT JOIN aqp_lineage l USING(trial_id)
                WHERE run_id=? ORDER BY position_no
                """,(rs,n)->new Lineage(rs.getString(1),rs.getString(2),rs.getString(3),rs.getInt(4)),runId);
    }

    /** 只继承同侧、同用例修订、相同题面和重复序号的位置。新增题和额外重复保留自己的根。 */
    public void inheritMatching(String child,String parent) {
        db.update("""
                UPDATE aqp_lineage c JOIN aqp_trial t ON t.trial_id=c.trial_id
                JOIN aqp_trial source ON source.run_id=? AND source.spec=t.spec
                JOIN aqp_lineage prior ON prior.trial_id=source.trial_id AND prior.repeat_no=c.repeat_no
                SET c.root_id=prior.root_id,c.parent_trial=prior.trial_id
                WHERE t.run_id=? AND c.parent_trial IS NULL
                """,parent,child);
    }

    /** 仅供事务内的新建试次使用，一次归因保留所选的确切原试次。 */
    public void inherit(String child,String parent) {
        int changed=db.update("""
                UPDATE aqp_lineage c JOIN aqp_trial t ON t.trial_id=?
                LEFT JOIN aqp_lineage p ON p.trial_id=t.trial_id
                SET c.root_id=COALESCE(p.root_id,t.trial_id),c.parent_trial=t.trial_id,
                    c.repeat_no=COALESCE(p.repeat_no,t.position_no)
                WHERE c.trial_id=? AND c.parent_trial IS NULL
                """,parent,child);
        if (changed!=1) throw conflict("试次父链发生变化");
    }

    /** 按试次定位所属批次，找不到时报告资源不存在。 */
    public String runOf(UUID trialId) {
        return db.queryForList("SELECT run_id FROM aqp_trial WHERE trial_id=?",String.class,trialId.toString())
                .stream().findFirst().orElseThrow(com.ai.aqp.exception.EvaluationException::missing);
    }

    /** 与任务入队共用事务。整批重跑继承原顺序，子集严格按源 ID 取父槽，不能重置为 1。 */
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
                parent = request.sourceTrials().isEmpty() ? parents.get(i) :
                        index.get(request.sourceTrials().get(i).toString());
                if (parent==null) throw conflict("父试次不存在");
            }
            params.add(new Object[]{child,parent==null?child:parent.root(),
                    parent==null?null:parent.trialId(),parent==null?i%request.repeats()+1:parent.ordinal()});
        }
        db.batchUpdate("INSERT INTO aqp_lineage VALUES(?,?,?,?)",params);
    }
}
