package com.ai.aqp.service.impl;

import com.ai.aqp.client.AgentReply;
import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.*;
import com.ai.aqp.dto.Workflow.Regrade;
import com.ai.aqp.runner.RunWorker;
import com.ai.aqp.service.RunService;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import static com.ai.aqp.exception.EvaluationException.*;

/** 独立评分修订仅供分析，绝不改写原试次、原问题状态或发布结论。 */
@Service
@RequiredArgsConstructor
public class RegradeService {
    private final RunService runs;
    private final RunWorker worker;
    private final JdbcTemplate db;

    /** 按提交顺序列出独立评分历史，供报告对照原判。 */
    public List<Regrade> list(String run) {
        return db.query("""
                SELECT g.seq,g.trial_id,UNIX_TIMESTAMP(g.created_at)*1000,g.actor,g.result
                FROM aqp_regrade g JOIN aqp_trial t USING(trial_id) WHERE t.run_id=? ORDER BY g.seq
                """,(r,n)->new Regrade(r.getLong(1),r.getString(2),java.time.Instant.ofEpochMilli(r.getLong(3)).toString(),
                r.getString(4),PlanCodec.decode(r.getString(5),TrialResult.class)),run);
    }

    /** 同一操作键只能用于同一试次，重判只追加记录。 */
    public void append(UUID trial,UUID key,String actor) {
        var prior=db.queryForList("SELECT trial_id FROM aqp_regrade WHERE intent_key=?",String.class,key.toString());
        if (!prior.isEmpty()) {
            if (!prior.contains(trial.toString())) throw conflict("重判编号已用于其他试次");
            return;
        }
        var t=runs.evidence(trial);
        var result=t.result();
        if (result==null || result.answer()==null || result.trace()==null
                || result.checks().isEmpty() && result.review()==null && result.assessment()==null)
            throw invalid("原答归属未核实或缺少判据，不允许重判");
        // 复用原答、原题修订及当时保存的 evidence，避免知识库更新改变原回答的评分依据。
        var reply=new AgentReply(result.answer(),result.trace(),null,true,
                result.review()==null?"":result.review().evidence());
        var grade=worker.score(t.item().spec(),reply,trial.toString());
        try {
            db.update("INSERT INTO aqp_regrade(trial_id,intent_key,actor,result) VALUES(?,?,?,?)",
                    trial.toString(),key.toString(),actor,PlanCodec.encode(grade));
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw conflict("重判已提交，请刷新评分记录");
        }
    }
}
