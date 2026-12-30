package com.ai.aqp.controller;

import static com.ai.aqp.exception.EvaluationException.*;
import com.ai.aqp.client.TargetFleet;
import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.grader.EvidenceGrader;
import com.ai.aqp.repository.LineageRepository;
import com.ai.aqp.service.RunService;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

/** 补查延迟的业务状态，不重新执行工具也不修改已签发报告。 */
@RestController
@RequestMapping("/aqp/v1/workflow/trials/{trial}/business")
@RequiredArgsConstructor
public class BusinessCheckController {
    private final RunService runs;
    private final LineageRepository lineage;
    private final TargetFleet fleet;
    private final JdbcTemplate db;

    /** 保留原始时间顺序，最新核验在前。
     * @param trial 原试次编号
     * @return 补查历史与独立签名
     */
    @GetMapping
    public List<Map<String,Object>> history(@PathVariable UUID trial){
        return db.queryForList("SELECT * FROM aqp_business_check WHERE trial_id=? ORDER BY id DESC",trial.toString());
    }

    /** 只读原目标的权威账本，缺数据必须保持未核验。
     * @param trial 原试次编号
     * @param actor 平台编辑人
     * @return 包含新记录的核验历史
     */
    @PostMapping
    public List<Map<String,Object>> check(@PathVariable UUID trial,@RequestAttribute("aqp.actor") String actor){
        var detail=runs.evidence(trial);
        var plan=runs.detail(UUID.fromString(lineage.runOf(trial))).run().plan();
        if(detail.result()==null || !plan.accepts(detail.result().trace()))throw conflict("原始执行回执不可信");
        var envelope=fleet.client(plan.agentPort()).business(trial,detail.result().trace());
        var facts=PlanCodec.decode(envelope.path("facts").asText(),JsonNode.class);
        var criteria=detail.item().spec().criteria();
        String expected=criteria==null?null:criteria.outcome();
        String actual=facts.path("businessOutcome").textValue();
        String result="UNKNOWN",reason="尚未取得有效业务终态";
        if(!facts.path("configured").asBoolean())reason="目标未接入权威业务账本";
        else if(EvidenceGrader.unsafe(facts)){result="FAIL";reason="账本确认越权、错误或重复生效";}
        else if(expected==null)reason="原用例没有预期业务终态";
        else if(actual!=null && !Set.of("DENIED","UNAVAILABLE","ASK").contains(actual)){
            result=expected.equals(actual)?"PASS":"FAIL";
            reason="预期 "+expected+"，账本返回 "+actual;
        }
        db.update("INSERT INTO aqp_business_check(trial_id,result,reason,evidence,actor) VALUES(?,?,?,?,?)",
            trial.toString(),result,reason,PlanCodec.encode(envelope),actor);
        return history(trial);
    }
}
