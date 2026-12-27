package com.ai.aqp.service;

import com.ai.aqp.client.TargetFleet;
import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.Duel.*;
import com.ai.aqp.dto.RunPlan;
import com.ai.aqp.repository.DuelRepository;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import static com.ai.aqp.exception.EvaluationException.conflict;

/** 所有显式选版操作共享部署校验，版本名、端口和制品摘要都不能单独证明配置相同。 */
@Component
@RequiredArgsConstructor
public class FrozenTargets {
    private final DuelRepository store;
    private final TargetFleet fleet;

    /** 新执行必须包含有效编排预算。旧快照保留原样，只能用于历史取证。 */
    public static JsonNode profile(String raw) {
        var m=PlanCodec.decode(raw,JsonNode.class);
        if(!"execution-profile-v2".equals(m.path("profileProtocol").asText()) ||
                !"main-prompt-v1".equals(m.path("promptProtocol").asText()) ||
                !m.hasNonNull("maxTasks") || !m.hasNonNull("taskTimeout") ||
                !m.hasNonNull("maxParallel") || !m.hasNonNull("turnInputTokens"))
            throw conflict("旧版清单缺少编排预算或主提示词，请升级 Agent 并重新冻结");
        return m;
    }

    /** 冻结版本与当前部署逐字匹配。登记停用后不再允许新运行或发布审核。 */
    public Version checked(UUID id) {
        var v=store.version(id.toString());
        var t=store.target(v.targetId(),false);
        if(!t.enabled()||t.port()!=v.port())throw conflict("目标已停用或端口变化");
        profile(v.manifest());
        if(!v.manifest().equals(fleet.verified(v.port())))throw conflict("运行配置已偏离冻结版本，请重新检测");
        return v;
    }

    /** 仅给通过本机授权、当前部署核验的历史证据提供诊断入口。 */
    public boolean accessible(RunPlan p) {
        try {
            UUID id=p.comparison()==null?p.request().versionId():UUID.fromString(p.comparison().versionId());
            if(id!=null && checked(id).port()!=p.agentPort())return false;
            return p.environment()!=null && p.environment().agent().equals(fleet.verified(p.agentPort()));
        } catch(com.ai.aqp.exception.EvaluationException unavailable) {
            return false;
        }
    }
}
