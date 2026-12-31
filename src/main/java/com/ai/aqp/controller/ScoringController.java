package com.ai.aqp.controller;

import com.ai.aqp.config.JudgeProperties;
import com.ai.aqp.grader.JudgePolicies;
import com.ai.aqp.security.Member;
import jakarta.validation.Valid;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

/** 展示已发布判据与实测一致性，配置写入由管理权限控制。 */
@RestController
@RequestMapping("/aqp/v1")
@RequiredArgsConstructor
public class ScoringController {
    private final JudgePolicies policies;
    private final JudgeProperties settings;
    private final JdbcTemplate db;
    private final com.ai.aqp.repository.RunRepository runs;

    /** 以原答为单位比较裁判和最新独立人工结论；一版多次重判只取最后一次计入一致率。
     * @return 配置历史、同版重复稳定性和跨版本变化
     */
    @GetMapping("/scoring")
    public Map<String,Object> scoring(){
        var rows=db.queryForList("""
            WITH all_grades AS (
                SELECT 'TRIAL' kind,trial_id source_id,0 seq,result->'$.review' payload FROM aqp_trial WHERE result->'$.review' IS NOT NULL
                UNION ALL SELECT 'TRIAL',trial_id,id,result->'$.review' FROM aqp_regrade
                UNION ALL SELECT 'ONLINE',turn_id,0,review FROM aqp_sample WHERE review IS NOT NULL
            ), grades AS (
                SELECT * FROM all_grades g WHERE (g.kind='ONLINE' AND NOT ?)
                OR (g.kind='TRIAL' AND EXISTS (SELECT 1 FROM aqp_trial t JOIN aqp_run r USING(run_id)
                    WHERE t.trial_id=g.source_id AND (COALESCE(r.plan->>'$.environment.policy','')='aics-criteria-v1/aics-metrics-v1')=?))
            ), scored AS (
                SELECT kind,source_id,seq,COALESCE(NULLIF(payload->>'$.policyVersion','null'),'0') ver,
                    payload->>'$.model' model_name,payload->>'$.verdict' verdict FROM grades
            ), votes AS (
                SELECT *,ROW_NUMBER() OVER(PARTITION BY kind,source_id,ver,model_name ORDER BY seq DESC) pos,
                    COUNT(*) OVER(PARTITION BY kind,source_id,ver,model_name) times,
                    MIN(verdict) OVER(PARTITION BY kind,source_id,ver,model_name) low_vote,
                    MAX(verdict) OVER(PARTITION BY kind,source_id,ver,model_name) high_vote
                FROM scored WHERE verdict IN ('PASS','FAIL')
            ), paired AS (
                SELECT v.*,COALESCE((SELECT a.decision FROM aqp_inspection_action a WHERE a.kind=v.kind
                    AND a.source_id=v.source_id AND a.action='REVIEW' ORDER BY a.id DESC LIMIT 1),i.decision) human,
                    LAG(v.verdict) OVER(PARTITION BY v.kind,v.source_id ORDER BY CAST(v.ver AS UNSIGNED),v.seq) previous_vote
                FROM votes v LEFT JOIN aqp_inspection i ON i.kind=v.kind AND i.source_id=v.source_id WHERE pos=1
            )
            SELECT ver,model_name,COUNT(*) answers,SUM(IF(human='PASS',1,0)) positive,
                SUM(IF(human='PASS' AND verdict='PASS',1,0)) positive_hit,
                SUM(IF(human='FAIL',1,0)) negative,SUM(IF(human='FAIL' AND verdict='FAIL',1,0)) negative_hit,
                SUM(times>1) repeated,SUM(times>1 AND low_vote=high_vote) stable_count,
                COUNT(previous_vote) compared,SUM(IF(previous_vote<>verdict,1,0)) changed_count
            FROM paired GROUP BY ver,model_name ORDER BY CAST(ver AS UNSIGNED) DESC
            """,runs.customerMode(),runs.customerMode());
        return Map.of("policy",policies.current(),"availableModel",settings.model(),"ready",policies.ready(),"comparison",rows,
            "history",policies.history());
    }

    /** 发布新的判分配置，历史评分保留原版本。
     * @param input 完整裁判快照
     * @param actor 当前管理员
     * @return 实际提交的配置
     */
    @PostMapping("/management/scoring")
    public JudgePolicies.Policy publish(@Valid @RequestBody JudgePolicies.Policy input,@RequestAttribute("aqp.member") Member actor){
        return policies.publish(input,actor.name());
    }
}
