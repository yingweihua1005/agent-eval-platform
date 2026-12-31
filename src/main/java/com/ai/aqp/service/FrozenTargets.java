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

/**
 * 解析冻结的目标清单，核对当前部署和历史诊断的访问条件。
 *
 * <p>所有显式选版操作共享部署校验，版本名、端口和制品摘要都不能单独证明配置相同。</p>
 */
@Component
@RequiredArgsConstructor
public class FrozenTargets {
    private final DuelRepository store;
    private final TargetFleet fleet;

    /**
     * 校验端口是否在部署授权范围内，不发网络请求，停用的目标仍允许取消排队任务。
     * @param port 冻结计划中的端口
     * @return 当前进程是否获准管理该端口
     */
    public boolean authorized(int port) {
        return fleet.ports().contains(port);
    }

    /**
     * 解析冻结清单，核对执行与提示词协议版本，并检查四项编排预算字段是否非空。这里不校验预算数值范围。
     *
     * @param raw 目标冻结时保存的配置原文
     * @return 冻结的运行配置
     * @throws com.ai.aqp.exception.EvaluationException 冻结清单缺少当前协议要求的编排预算或主提示词信息时
     */
    public static JsonNode profile(String raw) {
        var m=PlanCodec.decode(raw,JsonNode.class);
        if (com.ai.aqp.codec.EvaluationWire.PROTOCOL.equals(m.path("protocol").asText())) {
            if (!m.path("build").asText().matches("[0-9a-f]{64}") || !m.path("capabilities").isArray()
                    || !m.path("limits").isObject()) throw conflict("客服清单不完整");
            return m;
        }
        if(!"execution-profile-v2".equals(m.path("profileProtocol").asText()) ||
                !"main-prompt-v1".equals(m.path("promptProtocol").asText()) ||
                !m.hasNonNull("maxTasks") || !m.hasNonNull("taskTimeout") ||
                !m.hasNonNull("maxParallel") || !m.hasNonNull("turnInputTokens"))
            throw conflict("旧版清单缺少编排预算或主提示词，请升级 Agent 并重新冻结");
        return m;
    }

    /**
     * 核验部署后读取当前可执行的冻结版本。
     *
     * <p>冻结版本与当前部署逐字匹配。登记停用后不再允许新运行或发布审核。</p>
     *
     * @param id 冻结版本编号
     * @return 当前可执行的冻结版本
     * @throws com.ai.aqp.exception.EvaluationException 部署目标停用、端口改变或运行配置与冻结快照不符时
     */
    public Version checked(UUID id) {
        var v=store.version(id.toString());
        var t=store.target(v.targetId(),false);
        if(!t.enabled()||t.port()!=v.port())throw conflict("目标已停用或端口变化");
        profile(v.manifest());
        if(!v.manifest().equals(fleet.verified(v.port())))throw conflict("运行配置已偏离冻结版本，请重新检测");
        return v;
    }

    /**
     * 判断计划关联的诊断信息是否允许访问。
     *
     * <p>仅给通过本机授权、当前部署核验的历史证据提供诊断入口。</p>
     *
     * @param p 待核验的执行计划
     * @return 计划关联的诊断信息是否允许访问
     */
    public boolean accessible(RunPlan p) {
        try {
            // 对比任务从实验分支取版本，其他任务从请求取版本。未指定版本也要核对计划端口上当前签名清单。
            UUID id=p.comparison()==null?p.request().versionId():UUID.fromString(p.comparison().versionId());
            if(id!=null && checked(id).port()!=p.agentPort())return false;
            return p.environment()!=null && p.environment().agent().equals(fleet.verified(p.agentPort()));
        } catch(com.ai.aqp.exception.EvaluationException unavailable) {
            return false;
        }
    }
}
