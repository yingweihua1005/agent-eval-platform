package com.ai.aqp.client;

import com.ai.aqp.config.AqpProperties;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import static com.ai.aqp.exception.EvaluationException.conflict;

/**
 * 管理本机允许评测的部署，为每个目标提供问答客户端和版本核验。
 *
 * <p>可访问的本机隔离目标清单。工作台只能选择部署方授权的端口和制品，不能配置任意网络地址。</p>
 */
@Component
public class TargetFleet {
    private final Map<Integer,Endpoint> endpoints=new TreeMap<>();

    /**
     * 本机被测服务的连接信息。
     *
     * <p>部署编号以本机端口区分，构建摘要必须来自运行方，客户端不参与接口序列化。</p>
     *
     * @param build 目标制品摘要
     * @param client 该部署的问答客户端
     */
    private record Endpoint(String build,AskSseClient client) {}

    /**
     * 载入默认目标和部署方授权的附加端口。
     *
     * <p>服务端显式授权附加目标，复用同一隔离域的凭据。默认目标继续供旧入口使用。</p>
     *
     * @param cfg 默认目标及调用凭据配置
     * @param primary 默认目标客户端
     * @param list 额外授权的部署清单
     */
    public TargetFleet(AqpProperties cfg,AskSseClient primary,
                       @Value("${AQP_COMPARE_TARGETS:}") String list) {
        endpoints.put(cfg.agentPort(),new Endpoint(cfg.build(),primary));
        if(list.isBlank())return;
        for(String pair:list.split(",",-1)) {
            if(!pair.strip().matches("[0-9]{1,5}=[0-9a-f]{64}"))
                throw new IllegalArgumentException("AQP_COMPARE_TARGETS 应填写端口=制品摘要，以逗号分隔");
            String[] parts=pair.strip().split("=");
            int port=Integer.parseInt(parts[0]);
            if(port<1||port>65535||endpoints.containsKey(port)||endpoints.size()>=16)
                throw new IllegalArgumentException("评测目标端口无效、重复或超过 16 项");
            endpoints.put(port,new Endpoint(parts[1],new AskSseClient(primary,port,parts[1])));
        }
    }

    /** 复合工作流在获取项目锁前预读本次请求可能用到的已授权部署。 */
    public void prepareManifests(){
        for(var endpoint:endpoints.values())endpoint.client().manifest();
    }

    /**
     * 列出允许评测的本机端口。
     *
     * <p>只向页面提供允许选择的端口，实际配置另行验签。</p>
     *
     * @return 允许评测的本机端口
     */
    public List<Integer> ports(){return List.copyOf(endpoints.keySet());}

    /**
     * 按部署时登记的端口查找问答客户端，未授权的端口直接拒绝。
     *
     * @param port 本机服务端口
     * @return 指定端口的问答客户端
     * @throws com.ai.aqp.exception.EvaluationException 目标端口未获服务端授权时
     */
    public AskSseClient client(int port) {
        var ep=endpoints.get(port);
        if(ep==null)throw conflict("目标端口未在服务端授权，请检查隔离部署");
        return ep.client();
    }

    /**
     * 核验部署后读取指定目标的运行清单。
     *
     * @param port 本机服务端口
     * @return 指定目标的运行清单
     * @throws com.ai.aqp.exception.EvaluationException 端口未获授权，或目标不可达、构建不符、清单验签失败时
     */
    public String verified(int port) {
        var raw=client(port).manifest();
        if(raw.isBlank())throw conflict("端口 "+port+" 不可达、构建不符或回执验签未通过");
        return raw;
    }
}
