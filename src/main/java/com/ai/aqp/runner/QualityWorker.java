package com.ai.aqp.runner;

import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.config.AqpProperties;
import com.ai.aqp.config.JudgeProperties;
import com.ai.aqp.dto.*;
import com.ai.aqp.grader.ModelJudge;
import com.ai.aqp.repository.QualityRepository;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 定期交换在线策略和新增样本，独立于离线任务。轮询可以重放，落库按轮次幂等。 */
@Component
public class QualityWorker {
    private final QualityRepository repository;
    private final ModelJudge judge;
    private final JudgeProperties settings;
    private final String secret;
    private final String auth;
    private final URI url;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private long after;
    private volatile Delivery last;
    private volatile long synced;

    /** 初始化本机交换地址及靶场身份，通道口令与账号认证分别校验。 */
    public QualityWorker(QualityRepository repository, ModelJudge judge, JudgeProperties settings,
                         AqpProperties properties, @Value("${AQP_CHANNEL_KEY:}") String secret) {
        this.repository = repository;
        this.judge = judge;
        this.settings = settings;
        this.secret = secret;
        this.auth = properties.agentUser().isBlank() ? null : "Basic " + Base64.getEncoder().encodeToString(
                (properties.agentUser()+":"+properties.agentPassword()).getBytes(StandardCharsets.UTF_8));
        this.url = URI.create("http://127.0.0.1:"+properties.agentPort()+"/api/evaluation/exchange");
    }

    /** 一页样本及靶场确认的配置，由序号衔接下一次轮询。 */
    public record Delivery(long version, RetrievalProfile defaults, List<OnlineSample> samples, boolean connected) {}
    /** 向工作台展示通道状态、已同步版本、默认参数和可用裁判。 */
    public record Health(boolean connected, long version, RetrievalProfile defaults, String model) {}

    /** 根据最近一次成功交换时间判断连接是否仍然有效。 */
    public Health health() {
        Delivery state = last;
        return new Health(state != null && state.connected() && System.currentTimeMillis()-synced < 10000,
                state == null ? -1 : state.version(), state == null ? null : state.defaults(),
                settings.ready() ? settings.model() : "");
    }

    /** 周期推送当前策略并拉取新增样本，仅在入库后推进游标。 */
    @Scheduled(fixedDelay = 2000)
    public void exchange() {
        if (secret.length()<32) return;
        try {
            var request = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(4))
                    .header("X-Agent-Request","1").header("X-AQP-Channel",secret)
                    .header("Content-Type","application/json");
            if (auth != null) request.header("Authorization",auth);
            var payload = Map.of("policy",repository.current(),"after",after);
            var response = http.send(request.POST(HttpRequest.BodyPublishers.ofString(PlanCodec.encode(payload))).build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode()!=200) return;
            var delivery = PlanCodec.decode(response.body(),Delivery.class);
            for (var sample : delivery.samples()) {
                repository.ingest(sample);
                after = sample.sequence();
            }
            // 只缓存心跳和参数，健康检查无需持有用户问答正文。
            last = new Delivery(delivery.version(),delivery.defaults(),List.of(),delivery.connected());
            synced = System.currentTimeMillis();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.io.IOException | IllegalStateException ignored) {
            // 离线或版本不匹配时保留上次心跳，页面按超时显示未连接。
        }
    }

    /** 独立领取在线样本进行盲评，传入空金标以免引入题库标准。 */
    @Scheduled(fixedDelay = 500)
    public void review() {
        if (settings.ready()) repository.claim().ifPresent(s ->
                repository.finish(s.turnId(), judge.judge(s.question(),s.answer(),s.evidence(),null,s.tools())));
    }
}
