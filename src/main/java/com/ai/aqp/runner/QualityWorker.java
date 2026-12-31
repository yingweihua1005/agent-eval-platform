package com.ai.aqp.runner;

import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.config.AqpProperties;
import com.ai.aqp.config.JudgeProperties;
import com.ai.aqp.dto.*;
import com.ai.aqp.grader.GradingService;
import com.ai.aqp.repository.QualityRepository;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 定时同步问答端的抽样策略与在线样本，调度模型裁判完成质检。
 *
 * <p>定期交换在线策略和新增样本，独立于离线任务。轮询可以重放，落库按轮次幂等。</p>
 */
@Component
public class QualityWorker {
    /** 与首判、重判共用同一项目的裁判派发额度。 */
    @org.springframework.beans.factory.annotation.Autowired
    private ExecutionJournal journal;
    private final QualityRepository repository;
    /** 对在线样本进行盲评的模型裁判。 */
    private final GradingService judge;
    /** 当前裁判的启用条件与模型配置。 */
    private final JudgeProperties settings;
    /** 问答端同步通道的访问口令。 */
    private final String secret;
    /** 请求问答服务时使用的认证头。 */
    private final String auth;
    /** 样本与策略交换地址。 */
    private final URI url;
    /** 用于发送同步请求的客户端。 */
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    /** 连续失败达到三次后告警。 */
    private volatile int failures;
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(QualityWorker.class);
    private final com.ai.aqp.client.AskSseClient primary;
    /** 最近一次成功交换的版本和默认配置，不缓存样本正文。 */
    private volatile Delivery last;
    /** 上次成功同步的时间戳（毫秒），用于判断连接状态是否过期。 */
    private volatile long synced;

    /**
     * 为本机质检交换配置地址、通道口令和可选的账号认证头，保存在线盲评依赖。
     *
     * @param repository 质检策略及样本仓储
     * @param judge 在线评分使用的模型裁判
     * @param settings 模型裁判配置
     * @param properties 评测服务和被测目标配置
     * @param primary 检查默认目标当前是否允许通信
     * @param secret 质检同步通道口令
     */
    public QualityWorker(QualityRepository repository, GradingService judge, JudgeProperties settings,
                         AqpProperties properties, @Value("${AQP_CHANNEL_KEY:}") String secret,com.ai.aqp.client.AskSseClient primary) {
        this.primary=primary;
        this.repository = repository;
        this.judge = judge;
        this.settings = settings;
        this.secret = secret;
        this.auth = properties.agentUser().isBlank() ? null : "Basic " + Base64.getEncoder().encodeToString(
                (properties.agentUser()+":"+properties.agentPassword()).getBytes(StandardCharsets.UTF_8));
        this.url = URI.create("http://127.0.0.1:"+properties.agentPort()+"/api/evaluation/exchange");
    }

    /** 接收 Agent 同一事务返回的配置与待确认事件。
     * @param version 实验版本
     * @param defaults 服务默认参数
     * @param events 未确认事件
     * @param samplingVersion 抽检版本
     * @param pending 待确认数量
     * @param experimenting 是否实际分流
     * @param matched 有效授权账号数
     */
    public record Delivery(long version,RetrievalProfile defaults,List<QualityEvent> events,long samplingVersion,
                           int pending,boolean experimenting,int matched) {}

    /** 仅显示同步摘要，不在内存保留问答。
     * @param exchange 当前目标是否支持样本交换与策略下发，独立于心跳
     * @param connected 心跳是否有效
     * @param version 检索版本
     * @param defaults 服务默认参数
     * @param model 裁判模型
     * @param synced 上次同步毫秒时间戳
     * @param samplingVersion 生效抽检版本
     * @param pending 上次已知积压，负数表示未知
     * @param failures 连续失败次数
     * @param experimenting 上次实际分流状态
     * @param matched 有效授权账号数
     */
    public record Health(boolean exchange,boolean connected,long version,RetrievalProfile defaults,String model,long synced,
                         long samplingVersion,int pending,int failures,boolean experimenting,int matched) {}

    /** @return 最近同步状态，断线时保留最后的版本与积压数量 */
    public Health health(){
        var d=last;
        return new Health(primary.supportsExchange(),d!=null && System.currentTimeMillis()-synced<10000,d==null?-1:d.version(),
            d==null?null:d.defaults(),settings.ready()?settings.model():"",synced,d==null?-1:d.samplingVersion(),
            d==null?-1:d.pending(),failures,d!=null && d.experimenting(),d==null?0:d.matched());
    }

    /**
     * 写入前检查当前接入端是否能接收线上策略，防止将待发布配置误写给其他实例。
     * @throws com.ai.aqp.exception.EvaluationException 当前目标未接入线上质检交换通道
     */
    public void requireExchange() {
        if (!primary.supportsExchange())
            throw com.ai.aqp.exception.EvaluationException.conflict("当前目标未接入线上质检交换通道，可查询历史记录");
    }

    /** 响应成功后仅确认上一轮已经提交的编号，新批次逐条提交，失败后由 Agent 重投。 */
    @Scheduled(fixedDelay=2000)
    public void exchange(){
        if(!primary.supportsExchange() || primary.timeoutSeconds()==0) return;
        try {
            var request=HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(4))
                    .header("X-Agent-Request","1").header("X-AQP-Channel",secret).header("Content-Type","application/json");
            if(auth!=null) request.header("Authorization",auth);
            var ack=repository.pending(url.getPort());
            var payload=Map.of("policy",repository.current(),"sampling",repository.sampling(url.getPort()),"ack",ack);
            var response=http.send(request.POST(HttpRequest.BodyPublishers.ofString(PlanCodec.encode(payload))).build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if(response.statusCode()!=200) throw new IllegalStateException("交换失败");
            var d=PlanCodec.decode(response.body(),Delivery.class);
            repository.confirmed(ack);
            for(var event:d.events()) repository.ingest(url.getPort(),event);
            last=new Delivery(d.version(),d.defaults(),List.of(),d.samplingVersion(),d.pending(),d.experimenting(),d.matched());
            synced=System.currentTimeMillis();
            failures=0;
        } catch(InterruptedException e){
            Thread.currentThread().interrupt();
        } catch(java.io.IOException | RuntimeException e){
            if(++failures==3 || failures%30==0)
                LOG.warn("线上质检连续同步失败 port={} count={} type={}",url.getPort(),failures,e.getClass().getSimpleName());
        }
    }

    /**
     * 领取在线样本并将裁判结果写回质检库。
     *
     * <p>独立领取在线样本进行盲评，传入空金标以免引入题库标准。</p>
     */
    @Scheduled(fixedDelay = 500)
    public void review() {
        if (!primary.supportsExchange()) return;
        if (settings.ready()) journal.online().ifPresent(entry -> {
            var s=entry.getKey();
            journal.onlineResult(entry.getValue(),s.turnId(),judge.online(s));
        });
    }

    /** @return 最近一次成功同步的毫秒时间戳，尚未同步为零 */
    public long lastSync(){return synced;}
}
