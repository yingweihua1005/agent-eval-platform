package com.ai.aqp.controller;

import static com.ai.aqp.exception.EvaluationException.*;
import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.config.*;
import com.ai.aqp.dto.SamplingPlan;
import com.ai.aqp.repository.QualityRepository;
import com.ai.aqp.security.Member;
import jakarta.validation.Valid;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

/** 管理员发布主 Agent 的授权与规则。接入端口从服务配置取得，不允许客户端指定任意地址。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/aqp/v1/management/sampling")
public class SamplingController {
    private final AqpProperties properties;
    private final QualityRepository repository;
    private final JdbcTemplate db;
    private final JudgeProperties judge;
    private final com.ai.aqp.runner.QualityWorker worker;

    /** @return 实际端口、当前配置及最近变更。登录名只通过管理接口返回。 */
    @GetMapping
    public Map<String,Object> read(){
        int port=properties.agentPort();
        return Map.of("port",port,"plan",repository.sampling(port),"history",db.queryForList("""
            SELECT version,actor,created_at,config FROM aqp_sampling WHERE agent_port=? ORDER BY version DESC LIMIT 30
            """,port));
    }

    /** 按端口和版本追加发布记录，旧页面不能覆盖新授权。
     * @param input 页面加载时的原版本与新内容
     * @param actor 已认证的项目管理员
     * @return 已提交的新版本，是否生效另看同步状态
     * @throws com.ai.aqp.exception.EvaluationException 版本冲突、规则含糊或裁判不可用
     */
    @PostMapping
    public SamplingPlan publish(@Valid @RequestBody SamplingPlan input,@RequestAttribute("aqp.member") Member actor){
        int port=properties.agentPort();
        worker.requireExchange();
        if(repository.sampling(port).version()!=input.version())throw conflict("抽检配置已更新，请刷新");
        if(new HashSet<>(input.accounts()).size()!=input.accounts().size())throw invalid("授权账号重复");
        var names=new HashSet<String>();
        var priorities=new HashSet<Integer>();
        for(var r:input.rules()){
            if(!r.name().equals(r.name().strip()) || !names.add(r.name().toLowerCase(Locale.ROOT)) || !priorities.add(r.priority()))
                throw invalid("规则名称不能带首尾空格，名称和优先级分别唯一");
            if(r.until()>0 && r.until()<=r.from() || r.type().equals("SLOW") && r.slowMs()==0)
                throw invalid("检查生效区间和慢响应阈值");
            if(!input.accounts().isEmpty() && r.enabled() && r.percent()>0 && !judge.ready() && !r.type().equals("FAILED"))
                throw invalid("请先配置裁判模型");
        }
        var next=new SamplingPlan(input.version()+1,input.accounts(),input.rules());
        try {
            db.update("INSERT INTO aqp_sampling(agent_port,version,config,actor) VALUES(?,?,?,?)",port,next.version(),PlanCodec.encode(next),actor.name());
        } catch(DuplicateKeyException e){throw conflict("其他管理员已发布，请刷新");}
        return next;
    }
}
