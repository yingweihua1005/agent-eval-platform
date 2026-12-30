package com.ai.aqp.controller;

import com.ai.aqp.exception.EvaluationException;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** 为运行记录、评测报告和每日趋势提供相同的项目内筛选范围。旧版最近批次接口保留兼容。 */
@RestController
@RequestMapping("/aqp/v1/console")
@RequiredArgsConstructor
public class HistoryController {
    private final JdbcTemplate db;
    /** 以批次为单位筛选，任一问题命中都展示该批次的完整统计。 */
    private static final String FILTER="""
        FROM aqp_run r WHERE (?='' OR r.status=?)
        AND r.created_at>=FROM_UNIXTIME(?/1000.0) AND (?=0 OR r.created_at<FROM_UNIXTIME(?/1000.0))
        AND (?='' OR LOCATE(?,r.run_id)>0 OR LOCATE(?,r.plan->>'$.build')>0
          OR EXISTS(SELECT 1 FROM aqp_trial f WHERE f.run_id=r.run_id
          AND LOCATE(?,LOWER(f.spec->>'$.spec.question'))>0))
        """;
    /** 未完成、取消、异常与缺证均计入计划数，仅通过和失败属于可判结果。 */
    private static final String COUNTS="""
        COUNT(*) AS total, SUM(IF(t.result->>'$.verdict'='PASS',1,0)) AS passed,
        SUM(IF(t.result->>'$.verdict'='FAIL',1,0)) AS failed,
        SUM(IF(t.result->>'$.verdict'='ERROR',1,0)) AS errors,
        SUM(IF(t.result->>'$.verdict'='UNKNOWN',1,0)) AS undecided,
        SUM(t.status='CANCELLED') AS cancelled,
        SUM(IF(JSON_TYPE(t.result->'$.review')='OBJECT',1,0)) AS judge_count,
        SUM(IF(JSON_TYPE(t.spec->'$.spec.criteria.documents')='OBJECT',1,0)) AS retrieval_count
        """;

    /** 按批次创建时间倒序分页。趋势按北京时间和创建日期汇总完成批次，按执行次数加权。
     * @param page 从零开始的页码
     * @param limit 每页一至五十条
     * @param q 问题、构建或批次编号的一部分，空串不限
     * @param status 批次状态，空串不限
     * @param from 开始毫秒时间戳，包含，零为不限
     * @param until 结束毫秒时间戳，不包含，零为不限
     * @param daily 是否按日聚合，按日时只计完成批次
     * @return 匹配总条数及当前页，按日时总条数为有数据的天数。judge_count 统计已有 AI 评分的执行，retrieval_count 统计带文档标注的执行，供分析页选择有数据的批次
     * @throws EvaluationException 筛选或分页参数不合法
     */
    @GetMapping("/history")
    @Transactional(readOnly=true)
    public Map<String,Object> history(@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="15") int limit,
            @RequestParam(defaultValue="") String q,@RequestParam(defaultValue="") String status,
            @RequestParam(defaultValue="0") long from,@RequestParam(defaultValue="0") long until,
            @RequestParam(defaultValue="false") boolean daily){
        if(page<0 || limit<1 || limit>50 || q.length()>160 || from<0 || until<0 || until!=0 && until<=from
                || !Set.of("","QUEUED","RUNNING","CANCELLING","CANCELLED","DONE").contains(status)
                || daily && !status.isEmpty() && !"DONE".equals(status))throw EvaluationException.invalid("时间、状态或分页范围不正确");
        if(daily)status="DONE";
        String term=q.strip().toLowerCase(Locale.ROOT);
        var args=new ArrayList<Object>(List.of(status,status,from,until,until,term,term,term,term));
        String day="FLOOR((UNIX_TIMESTAMP(r.created_at)+28800)/86400)";
        var total=db.queryForObject("SELECT "+(daily?"COUNT(DISTINCT "+day+")":"COUNT(*)")+" "+FILTER,Long.class,args.toArray());
        args.add(limit);
        args.add((long)page*limit);
        // 先截取当前页的批次，再关联执行明细。趋势也只返回每日计数，不传输原始对话。
        String statement=daily?
            "SELECT b.day_no,COUNT(DISTINCT b.run_id) AS batches,"+COUNTS+" FROM (SELECT r.run_id,"+day+" AS day_no "+
                FILTER+") b JOIN aqp_trial t USING(run_id) GROUP BY b.day_no ORDER BY b.day_no DESC LIMIT ? OFFSET ?":
            """
            SELECT b.run_id AS id,b.status,b.created,b.build,b.agent_port,b.question,b.selection,
            """+COUNTS+"""
            FROM (SELECT r.id AS sort_id,r.run_id,r.status,CAST(UNIX_TIMESTAMP(r.created_at)*1000 AS UNSIGNED) AS created,
                  r.plan->>'$.build' AS build,r.plan->>'$.agentPort' AS agent_port,
                  r.plan->>'$.request.items[0].spec.question' AS question,r.plan->>'$.request.selection' AS selection
            """+FILTER+"""
              ORDER BY r.created_at DESC,r.id DESC LIMIT ? OFFSET ?) b
            JOIN aqp_trial t USING(run_id)
            GROUP BY b.sort_id,b.run_id,b.status,b.created,b.build,b.agent_port,b.question,b.selection
            ORDER BY b.created DESC,b.sort_id DESC
            """;
        return Map.of("total",total,"items",db.queryForList(statement,args.toArray()));
    }
}
