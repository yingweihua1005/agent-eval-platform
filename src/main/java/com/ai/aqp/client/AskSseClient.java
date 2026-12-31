package com.ai.aqp.client;

import com.ai.aqp.config.AqpProperties;
import com.ai.aqp.dto.AgentTrace;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.stereotype.Component;

/**
 * 通过 SSE 向被测 Agent 提问，核对会话历史，验证执行回执并补充诊断用量。
 *
 * <p>每次调用建立新会话。只接收问题和执行编号，客户端拿不到判分规则。</p>
 */
@Component
public class AskSseClient {

    private static final ObjectMapper JSON = new ObjectMapper();
    /** 一次响应最多允许读取的字节数。 */
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    /** 发起提问及会话核验的客户端。 */
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
    /** 被测服务的本机地址。 */
    private final URI origin;
    private final org.springframework.jdbc.core.JdbcTemplate db;

    /** @return 本次调用的请求超时秒数，未登记默认连接沿用原值，停用时返回零 */
    public int timeoutSeconds() {
        return db.queryForList("SELECT IF(enabled,timeout_seconds,0) FROM aqp_eval_target WHERE port=?",
                Integer.class,origin.getPort()).stream().findFirst().orElse(isAics()?0:90);
    }
    /** 被测账号的认证请求头。 */
    private final String auth;
    /** 访问评测通道所需的口令。 */
    @org.springframework.beans.factory.annotation.Value("${AQP_CHANNEL_KEY:}")
    private String channelKey = "";
    /** 是否将本次调用标记为模拟来源。 */
    @org.springframework.beans.factory.annotation.Value("${AQP_SIMULATION:false}")
    private boolean simulation;

    /** 回执应匹配的构建标识。 */
    private final String expectedBuild;
    /** 由部署显式选择的客服适配器。旧客户端的手工测试构造不注册该适配器。 */
    @org.springframework.beans.factory.annotation.Autowired
    private AicsClient aics;

    /**
     * 指示客户端是否实现线上样本交换及检索配置下发。只能向具有该通道的目标发送同步凭据。
     * @return 已装配线上交换接口时为真，连通性另由同步心跳判定
     */
    public boolean supportsExchange() {
        return !isAics() && channelKey.length()>=32;
    }

    /** @return 当前部署是否专用于客服评测 */
    public boolean isAics() {
        return aics != null && aics.enabled();
    }

    /** @return 当前目标的客服适配器，非客服目标拒绝跨协议调用 */
    public AicsClient aics() {
        if (!isAics()) throw new IllegalStateException("目标未配置客服协议");
        return aics;
    }
    /** 与裁判地址共同参与身份绑定的账号。 */
    private final String principal;
    /** 用于核验回执与槽位的密钥。 */
    @org.springframework.beans.factory.annotation.Value("${AQP_RECEIPT_KEY:}")
    private String receiptKey="";
    /** 被测端应声明的环境标识。 */
    @org.springframework.beans.factory.annotation.Value("${AQP_ISOLATED_ENV:}")
    private String environment="";

    /**
     * 为默认评测目标配置请求地址、认证信息和期望构建。
     *
     * <p>固定本机靶场和预期构建，使用独立于工作台的靶场账号。</p>
     *
     * @param db 当前项目目标配置库
     * @param properties 评测服务和被测目标配置
     */
    @org.springframework.beans.factory.annotation.Autowired
    public AskSseClient(AqpProperties properties,org.springframework.jdbc.core.JdbcTemplate db) {
        this.db=db;
        expectedBuild=properties.build();
        principal=properties.agentUser();
        origin = URI.create("http://127.0.0.1:" + properties.agentPort());
        auth = properties.agentUser().isBlank() ? null : "Basic " + Base64.getEncoder().encodeToString(
                (properties.agentUser() + ":" + properties.agentPassword()).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 复用默认客户端的认证信息，为选定版本创建独立问答客户端。
     *
     * <p>仅由服务端部署白名单构造分支客户端。固定回环地址，不接受用户提供的 URL 或凭据。</p>
     *
     * @param source 提供认证及通道配置的原客户端
     * @param port 本机服务端口
     * @param build 被测服务的构建标识
     */
    AskSseClient(AskSseClient source,int port,String build) {
        db=source.db;
        aics=source.aics;
        expectedBuild=build;
        principal=source.principal;
        origin=URI.create("http://127.0.0.1:"+port);
        auth=source.auth;
        channelKey=source.channelKey;
        simulation=source.simulation;
        receiptKey=source.receiptKey;
        environment=source.environment;
    }

    /**
     * 构建带被测服务认证信息的请求构造器。
     *
     * <p>为相对路径附加靶场身份和超时，不向其他服务转发工作台口令。</p>
     *
     * @param path 被测服务的相对请求路径
     * @return 带被测服务认证信息的请求构造器
     */
    private HttpRequest.Builder request(String path) {
        var builder = HttpRequest.newBuilder(origin.resolve(path)).timeout(Duration.ofSeconds(90));
        if (auth != null) {
            builder.header("Authorization", auth);
        }
        return builder;
    }

    /**
     * 读取被测服务的运行清单。
     *
     * <p>预检、重新提交和审批都从受信任通道取实际启动配置。无回执的旧服务仅允许探索。</p>
     *
     * @return 通过验签且构建、环境均匹配的快照原文。未启用核验、响应异常或验证失败时返回空字符串
     */
    public String manifest() {
        // 同一工作台请求只读一次签名，复合提交在取得项目锁前预读。后台派发没有请求上下文，始终重新验签。
        var request=org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if(request==null)return readManifest();
        String key="aqp.manifest."+origin.getPort();
        if(request.getAttribute(key,0) instanceof String raw)return raw;
        String raw=readManifest();
        request.setAttribute(key,raw,0);
        return raw;
    }

    /** @return 实时读取且验签通过的清单，失败返回空字符串 */
    private String readManifest() {
        if (isAics()) return aics.manifest();
        if (simulation || channelKey.length()<32 || receiptKey.length()<32) return "";
        try {
            var req=request("/api/evaluation/manifest").timeout(Duration.ofSeconds(3))
                    .header("X-AQP-Channel",channelKey).header("X-Agent-Request","1").GET().build();
            var reply=client.send(req,HttpResponse.BodyHandlers.ofString());
            if(reply.statusCode()!=200) return "";
            var data=JSON.readTree(reply.body());
            String raw=data.path("snapshot").asText("");
            if(raw.isEmpty() || !java.security.MessageDigest.isEqual(sign(receiptKey,"manifest-v2",raw),
                    java.util.HexFormat.of().parseHex(data.path("proof").asText("")))) return "";
            // 签名覆盖的是快照原文。验签后还要核对预期部署，避免把同一通道上的其他构建当作当前目标。
            var fields=JSON.readTree(raw);
            if(expectedBuild.equals(fields.path("build").asText()) && environment.equals(fields.path("environment").asText()))
                return raw;
        } catch(InterruptedException e) { Thread.currentThread().interrupt(); }
        catch(IOException | IllegalArgumentException ignored) { /* 服务不可用时不得复用上一次的旧配置。 */ }
        return "";
    }

    /**
     * 计算评测身份与裁判端点的绑定指纹。
     *
     * <p>配置身份和裁判地址只展示不可逆的域内指纹。</p>
     *
     * @param judgeUrl 裁判服务地址
     * @return 回执密钥至少 32 个字符时返回绑定指纹，否则返回空串
     */
    public String binding(String judgeUrl) {
        if (isAics()) return com.ai.aqp.codec.EvaluationWire.digest(
                "AICS-EVAL/1/" + principal + "/" + origin.getPort() + "/" + judgeUrl);
        return receiptKey.length()<32?"":java.util.HexFormat.of().formatHex(sign(receiptKey,"binding",principal,judgeUrl));
    }

    /**
     * 计算供回执比对的脱敏槽位值。
     *
     * <p>原始槽位仅在验收端短暂参与比对，不回传给被测服务。</p>
     *
     * @param trial 评测试次编号
     * @param value 需要脱敏匹配的槽位原值
     * @return 绑定试次编号的槽位摘要，回执密钥不足 32 个字符时返回空串
     */
    public String slot(String trial,String value) {
        return receiptKey.length()<32?"":java.util.HexFormat.of().formatHex(sign(receiptKey,"slot",trial,value));
    }

    /**
     * 以试次号提交一次提问并等候会话核验，按配置的问答时限另留 5 秒核验会话。超时或中断会请求取消任务，执行结果未知时不自动重发。
     *
     * @param trialId 评测试次编号
     * @param question 用户提交的问题原文
     * @return 含回答、执行证据和核验状态的响应，失败时携带错误信息
     */
    public AgentReply ask(String trialId, String question) {
        return ask(trialId,question,95);
    }

    /**
     * 本次问答受端口配置和任务剩余时间共同约束。
     * @param trialId 试次唯一编号
     * @param question 冻结问题
     * @param remaining 本次任务剩余秒数
     * @return 已核验响应或传输错误，超时绝不重发
     */
    public AgentReply ask(String trialId,String question,int remaining) {
        if (isAics()) throw new IllegalStateException("客服平台必须绑定完整试次");
        // 按派发时的实际开关复查，避免预检后停用仍继续发送。
        int seconds=Math.min(timeoutSeconds(),remaining);
        if (seconds==0) return AgentReply.error("目标已停用，未发送请求",null);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(remaining);
            var task = executor.submit(() -> send(trialId, question, seconds));
            try {
                // 读取 SSE 正文也必须遵守问答时限。仅收到完整回答后才开始计算会话核对的时间。
                var reply=task.get(seconds,TimeUnit.SECONDS);
                if(reply.error()!=null)return reply;
                long budget=Math.min(TimeUnit.SECONDS.toNanos(5),deadline-System.nanoTime());
                if(budget<=0)return reply;
                var check=executor.submit(()->reconcile(reply,question,trialId));
                try{
                    return check.get(budget,TimeUnit.NANOSECONDS);
                }catch(TimeoutException | ExecutionException e){
                    // 核对失败时仍保留已取得的原答，禁止把未核验内容交给裁判。
                    return reply;
                }finally{
                    check.cancel(true);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return AgentReply.error("执行中断，需核实靶场状态", null);
            } catch (TimeoutException e) {
                return AgentReply.error("等待回答超时，未确认执行结果", null);
            } catch (ExecutionException e) {
                return AgentReply.error("靶场连接失败，请检查服务与账号", null);
            } finally {
                task.cancel(true);
            }
        }
    }

    /**
     * 发起流式问答并解码事件。
     *
     * <p>以试次编号作为幂等键发起新会话，完整解码后再读回问答对账。</p>
     *
     * @param trialId 评测试次编号
     * @param question 用户提交的问题原文
     * @param seconds 本次问答请求时限（秒）
     * @return 尚未对账的回答，由调用方单独核对会话，非成功响应、事件格式错误或超出大小限制时返回错误记录
     * @throws IOException 问题序列化、问答请求发送或事件流读写失败时
     * @throws InterruptedException 等待问答时被中断
     */
    private AgentReply send(String trialId, String question, int seconds) throws IOException, InterruptedException {
        String body = JSON.writeValueAsString(Map.of("question", question, "requestId", trialId));
        var builder = request("/api/ask").timeout(Duration.ofSeconds(seconds));
        // 通道口令用于请求离线扩展字段，靶场还会核对来源地址和当前账号。
        if (channelKey.length() >= 32) builder.header("X-AQP-Channel", channelKey);
        var req = builder.header("X-Agent-Request", "1")
                .header("Content-Type", "application/json").header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        var response = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
        try (var input = response.body()) {
            if (response.statusCode() != 200) {
                return AgentReply.error("靶场 HTTP " + response.statusCode(), null);
            }
            if (!response.headers().firstValue("content-type").orElse("").startsWith("text/event-stream")) {
                return AgentReply.error("响应不是 SSE", null);
            }
            // 多读一个字节区分刚好达到上限与被截断的流。
            byte[] data = input.readNBytes(MAX_BYTES + 1);
            if (data.length > MAX_BYTES) {
                return AgentReply.error("事件流超过 2 MiB", null);
            }
            // 只有完整的 done 帧才能与历史记录比对。解析报错时直接返回，保留最初的失败原因。
            return decodeStream(new ByteArrayInputStream(data));
        }
    }

    /**
     * 读回历史并比对本次问答。
     *
     * <p>读回不一致时保留原回答供人工核实，绝不生成通过结论。</p>
     *
     * @param reply Agent 返回的回答、执行轨迹及核验状态
     * @param question 用户提交的问题原文
     * @param trialId 评测试次编号
     * @return 问答匹配时返回已核验归属的回答，读取失败或不匹配时保留原响应
     * @throws InterruptedException 读取会话或补充执行诊断时被中断
     */
    private AgentReply reconcile(AgentReply reply, String question, String trialId) throws InterruptedException {
        var req = request("/api/sessions/" + reply.trace().sessionId() + "?limit=1")
                .timeout(Duration.ofSeconds(5)).GET().build();
        try {
            var response = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
            try (var input = response.body()) {
                if (response.statusCode() == 200) {
                    byte[] data = input.readNBytes(MAX_BYTES + 1);
                    if (data.length <= MAX_BYTES && matches(JSON.readTree(data), question, reply)) {
                        // verified 只表示持久化问答一致。执行来源是否可信由 verify 返回的 trace 单独表示。
                        return new AgentReply(reply.answer(), verify(reply,question,trialId), null, true, reply.evidence());
                    }
                }
            }
        } catch (IOException ignored) {
            // 对账失败不将靶场内部异常写进报告。
        }
        return reply;
    }

    /**
     * 校验回执签名和执行来源。
     *
     * <p>先对账会话，再核验本次请求与制品。缺密钥、错版或回放只能作探索。</p>
     *
     * @param reply Agent 返回的回答、执行轨迹及核验状态
     * @param question 用户提交的问题原文
     * @param trial 评测试次编号
     * @return 仅在执行来源和签名均通过时标记 ISOLATED，否则返回不带回执的回放、模拟或未核验轨迹
     * @throws InterruptedException 补充诊断信息时被中断
     */
    private AgentTrace verify(AgentReply reply,String question,String trial) throws InterruptedException {
        var t=diagnostics(reply.trace()).classify(simulation);
        // 分类后的轨迹不带回执。只从原始响应取出待核验内容，验签通过后再放回可信轨迹。
        var r=reply.trace().receipt();
        if (simulation || t.replayed() || r==null || receiptKey.length()<32 || channelKey.length()<32
                || !environment.matches("[A-Za-z0-9_-]{1,64}") || !environment.equals(r.environment())
                || !expectedBuild.matches("[a-f0-9]{64}") || !expectedBuild.equals(r.build())
                || !r.proof().matches("[0-9a-f]{64}")) return t;
        // 按 ExecutionReceipt.issue 的原始顺序重建签名输入，不能对 evidence 重新排版或裁剪。
        byte[] expected=sign(receiptKey,"aqp-v2",environment,r.build(),trial,t.sessionId(),t.turnId(),
                Integer.toString(t.attemptNo()),question,reply.answer(),reply.evidence(),r.tools(),r.snapshot(),r.facts());
        if (!java.security.MessageDigest.isEqual(expected,java.util.HexFormat.of().parseHex(r.proof()))) return t;
        return new AgentTrace(t.sessionId(),t.turnId(),t.attemptNo(),false,t.usage(),"ISOLATED",r);
    }

    /**
     * 计算执行回执的消息认证码。
     *
     * <p>v2 协议按 UTF-8 字节长度分帧，避免不同字段组合产生相同消息。密钥与 HTTP 通道口令分离。</p>
     *
     * @param key 用于回执核验的签名密钥
     * @param fields 按协议顺序排列的签名字段
     * @return 签名字节
     */
    private static byte[] sign(String key, String... fields) {
        try {
            var mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(key.getBytes(java.nio.charset.StandardCharsets.UTF_8),"HmacSHA256"));
            for (String value : fields) {
                byte[] bytes = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                mac.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
                mac.update(bytes);
            }
            return mac.doFinal();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException("无法处理隔离回执",e);
        }
    }

    /**
     * 读取指定字段的非负计数，缺报时为空。
     *
     * @param n 包含用量数据的诊断节点
     * @param key 要读取的计数字段名
     * @return 指定字段的非负计数，缺报时为空
     */
    private Long number(JsonNode n,String key) {
        return n.path(key).isIntegralNumber() && n.get(key).asLong()>=0?n.get(key).asLong():null;
    }

    /**
     * 从诊断接口补充用量。
     *
     * <p>仅读取授权诊断中的用量列，不回传预览正文。诊断异步到达不影响回答对账。</p>
     *
     * @param t 待补充用量的执行轨迹
     * @return 通道密钥不足时保留原轨迹，否则附加匹配尝试的用量或缺报、未到达等状态
     * @throws InterruptedException 等待诊断响应或两次轮询间休眠时被中断
     */
    private AgentTrace diagnostics(AgentTrace t) throws InterruptedException {
        String state="未到达";
        if (channelKey.length()<32) return t;
        try {
            var req=request("/api/diagnostics/turns/"+t.turnId()).timeout(Duration.ofSeconds(2)).GET().build();
            // 诊断由问答端异步写入。成功响应里尚无对应尝试时最多再查两次，HTTP 错误则停止轮询。
            for(int i=0;i<3;i++) {
                if (i>0) Thread.sleep(100L*i);
                var res=client.send(req,HttpResponse.BodyHandlers.ofByteArray());
                if (res.statusCode()!=200) {state="诊断 HTTP "+res.statusCode();break;}
                for(var row:JSON.readTree(res.body())) {
                    // 同一轮可能重试。会话、轮次和尝试号必须全部一致，才能把模型调用量计入本次执行。
                    if (!t.turnId().equals(row.path("turn_id").asText())
                            || !t.sessionId().equals(row.path("session_id").asText())
                            || t.attemptNo()!=row.path("attempt_no").asInt()) continue;
                    int calls=row.path("model_calls").asInt(), reported=row.path("usage_count").asInt();
                    Long input=number(row,"input_tokens"),output=number(row,"output_tokens");
                    // 只有执行编号有效、每次模型调用都报告了用量且输入输出计数有效，才标为完整。缓存计数可以缺失。
                    state=!row.path("execution_id").asText("").isBlank() && calls>0 && calls==reported && input!=null && output!=null?"完整":"用量缺报";
                    return new AgentTrace(t.sessionId(),t.turnId(),t.attemptNo(),t.replayed(),
                            new AgentTrace.Usage(row.path("execution_id").asText(),input,output,number(row,"cached_tokens"),
                                    calls,reported,number(row,"first_text_ms"),number(row,"total_ms"),state));
                }
            }
        } catch (IOException | RuntimeException e) { state="诊断不可用"; }
        return new AgentTrace(t.sessionId(),t.turnId(),t.attemptNo(),t.replayed(),
                new AgentTrace.Usage(null,null,null,null,0,0,null,null,state));
    }

    /**
     * 判断历史记录是否与本次请求和回答一致。
     *
     * <p>两条消息必须同属本轮本次尝试，且角色、问题与答案逐一相符。</p>
     *
     * @param history 从会话接口读回的消息记录
     * @param question 用户提交的问题原文
     * @param reply Agent 返回的回答、执行轨迹及核验状态
     * @return 历史记录是否与本次请求和回答一致
     */
    static boolean matches(JsonNode history, String question, AgentReply reply) {
        AgentTrace trace = reply.trace();
        if (history == null || !trace.sessionId().equals(history.path("sessionId").asText())) {
            return false;
        }
        var messages = history.path("messages");
        if (!messages.isArray() || messages.size() != 2) {
            return false;
        }
        for (int i = 0; i < 2; i++) {
            var msg = messages.get(i);
            if (!trace.turnId().equals(msg.path("turnId").asText())
                    || trace.attemptNo() != msg.path("attemptNo").asInt()
                    || !(i == 0 ? "user" : "assistant").equals(msg.path("role").asText())
                    || !(i == 0 ? question : reply.answer()).equals(msg.path("content").textValue())) {
                return false;
            }
        }
        return true;
    }

    /**
     * 解析问答事件流。
     *
     * <p>以空行作为事件边界，验证完整事件流，只采信一次 done 中的最终答案。</p>
     *
     * @param input 问答接口返回的 SSE 字节流
     * @return 成功时返回尚未对账的回答，失败时保留错误和已解析的定位信息。读取结束后关闭输入流
     */
    static AgentReply decodeStream(InputStream input) {
        AgentTrace trace = null;
        String event = "", answer = null, evidence = "";
        var data = new StringBuilder();
        try (var lines = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder()))) {
            String line;
            while ((line = lines.readLine()) != null) {
                if (line.startsWith(":")) continue;
                if (line.startsWith("event:")) event = line.substring(6).strip();
                if (line.startsWith("data:")) data.append(line.substring(5)).append('\n');
                if (!line.isEmpty()) continue;
                if (data.isEmpty() && event.isEmpty()) continue;
                var node = JSON.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .readTree(data.toString());
                if (answer != null || node == null || !node.isObject()) {
                    return AgentReply.error("非法或重复终态", trace);
                }
                switch (event) {
                    case "start" -> {
                        if (trace != null) {
                            return AgentReply.error("重复 start", trace);
                        }
                        String session = UUID.fromString(node.path("sessionId").asText()).toString();
                        String turn = UUID.fromString(node.path("turnId").asText()).toString();
                        int attempt = node.path("attemptNo").asInt();
                        if (attempt < 1) {
                            return AgentReply.error("缺少执行次数", null);
                        }
                        trace = new AgentTrace(session, turn, attempt, node.path("replayed").asBoolean());
                    }
                    case "error" -> { return AgentReply.error("Agent 返回执行错误", trace); }
                    // 增量片段只检查格式。最终判分使用 done 中服务端提交的完整回答，避免重复拼接。
                    case "delta" -> {
                        if (trace == null || !node.path("text").isTextual()) {
                            return AgentReply.error("非法 delta", trace);
                        }
                    }
                    case "done" -> {
                        if (trace == null || !trace.sessionId().equals(node.path("sessionId").asText())
                                || !node.path("answer").isTextual()) {
                            return AgentReply.error("回答与执行不匹配", trace);
                        }
                        answer = node.get("answer").textValue();
                        // 只从 done 取本轮知识原文。重放或普通响应可省略该字段，缺失时不能从答案推测依据。
                        evidence = node.path("evidence").asText("");
                        var r=node.path("receipt");
                        if (r.isObject()) trace=trace.withReceipt(new AgentTrace.Receipt(r.path("environment").asText(""),
                                r.path("build").asText(""),r.path("tools").asText(""),r.path("proof").asText(""),r.path("snapshot").asText(""),r.path("facts").asText("")));
                    }
                    default -> { return AgentReply.error("无法识别的事件", trace); }
                }
                event = "";
                data.setLength(0);
            }
        } catch (IOException | IllegalArgumentException e) {
            return AgentReply.error("事件解码失败", trace);
        }
        // 即使已经收到回答，也要拒绝尾部未以空行结束的残缺事件。
        if (answer == null || !event.isEmpty() || !data.isEmpty()) {
            return AgentReply.error("事件流未完整结束", trace);
        }
        if (answer.isBlank()) {
            return AgentReply.error("未收到有效回答", trace);
        }
        return new AgentReply(answer, trace, null, false, evidence);
    }
    /** 用原试次和轮次补查签名账本。回执必须同时绑定受信环境、原始制品和两侧编号。
     * @param trial 原平台试次
     * @param trace 已验签的原始执行轨迹
     * @return 验签通过的白名单结果，不含用户原文
     * @throws com.ai.aqp.exception.EvaluationException 目标暂停、请求失败或来源不匹配
     */
    public com.fasterxml.jackson.databind.JsonNode business(java.util.UUID trial,AgentTrace trace){
        if (isAics()) throw com.ai.aqp.exception.EvaluationException.conflict("客服评测未开放业务补查");
        var r=trace.receipt();
        if(timeoutSeconds()==0 || simulation || channelKey.length()<32 || receiptKey.length()<32 ||
                r==null || !environment.equals(r.environment()) || !trace.trusted(r.build()))
            throw com.ai.aqp.exception.EvaluationException.conflict("来源未核实或目标已停用");
        try{
            var turn=java.util.UUID.fromString(trace.turnId());
            var req=request("/api/evaluation/business?trial="+trial+"&turn="+turn+"&build="+r.build())
                    .timeout(Duration.ofSeconds(5)).header("X-AQP-Channel",channelKey).header("X-Agent-Request","1").GET().build();
            var response=client.send(req,HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()!=200)throw new java.io.IOException();
            var envelope=com.ai.aqp.codec.PlanCodec.decode(response.body(),com.fasterxml.jackson.databind.JsonNode.class);
            var body=envelope.path("facts").asText();
            var expected=sign(receiptKey,"business-v1",environment,r.build(),trial.toString(),turn.toString(),body);
            if(!java.security.MessageDigest.isEqual(expected,java.util.HexFormat.of().parseHex(envelope.path("proof").asText())))
                throw new java.io.IOException();
            return envelope;
        }catch(InterruptedException ex){
            Thread.currentThread().interrupt();
            throw com.ai.aqp.exception.EvaluationException.conflict("核验中断，请稍后重试");
        }catch(java.io.IOException | RuntimeException ex){
            throw com.ai.aqp.exception.EvaluationException.conflict("目标不可用或补充回执未通过核验");
        }
    }
}
