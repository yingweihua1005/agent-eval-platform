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

/** 每次调用建立新会话。只接收问题和执行编号，客户端拿不到判分规则。 */
@Component
public class AskSseClient {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
    private final URI origin;
    private final String auth;
    @org.springframework.beans.factory.annotation.Value("${AQP_CHANNEL_KEY:}")
    private String channelKey = "";
    @org.springframework.beans.factory.annotation.Value("${AQP_SIMULATION:false}")
    private boolean simulation;

    private final String expectedBuild;
    private final String principal;
    @org.springframework.beans.factory.annotation.Value("${AQP_RECEIPT_KEY:}")
    private String receiptKey="";
    @org.springframework.beans.factory.annotation.Value("${AQP_ISOLATED_ENV:}")
    private String environment="";

    /** 固定本机靶场和预期构建，使用独立于工作台的靶场账号。 */
    @org.springframework.beans.factory.annotation.Autowired
    public AskSseClient(AqpProperties properties) {
        expectedBuild=properties.build();
        principal=properties.agentUser();
        origin = URI.create("http://127.0.0.1:" + properties.agentPort());
        auth = properties.agentUser().isBlank() ? null : "Basic " + Base64.getEncoder().encodeToString(
                (properties.agentUser() + ":" + properties.agentPassword()).getBytes(StandardCharsets.UTF_8));
    }

    /** 仅由服务端部署白名单构造分支客户端。固定回环地址，不接受用户提供的 URL 或凭据。 */
    AskSseClient(AskSseClient source,int port,String build) {
        expectedBuild=build;
        principal=source.principal;
        origin=URI.create("http://127.0.0.1:"+port);
        auth=source.auth;
        channelKey=source.channelKey;
        simulation=source.simulation;
        receiptKey=source.receiptKey;
        environment=source.environment;
    }

    /** 为相对路径附加靶场身份和超时，不向其他服务转发工作台口令。 */
    private HttpRequest.Builder request(String path) {
        var builder = HttpRequest.newBuilder(origin.resolve(path)).timeout(Duration.ofSeconds(90));
        if (auth != null) {
            builder.header("Authorization", auth);
        }
        return builder;
    }

    /** 预检、重新提交和审批都从受信任通道取实际启动配置。无回执的旧服务仅允许探索。 */
    public String manifest() {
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
            var fields=JSON.readTree(raw);
            if(expectedBuild.equals(fields.path("build").asText()) && environment.equals(fields.path("environment").asText()))
                return raw;
        } catch(InterruptedException e) { Thread.currentThread().interrupt(); }
        catch(IOException | IllegalArgumentException ignored) { /* 服务不可用时不得复用上一次的旧配置。 */ }
        return "";
    }

    /** 配置身份和裁判地址只展示不可逆的域内指纹。 */
    public String binding(String judgeUrl) {
        return receiptKey.length()<32?"":java.util.HexFormat.of().formatHex(sign(receiptKey,"binding",principal,judgeUrl));
    }

    /** 原始槽位仅在验收端短暂参与比对，不回传给被测服务。 */
    public String slot(String trial,String value) {
        return receiptKey.length()<32?"":java.util.HexFormat.of().formatHex(sign(receiptKey,"slot",trial,value));
    }

    /** 总时限覆盖响应读取及会话对账。执行归属不明时禁止自动补发。 */
    public AgentReply ask(String trialId, String question) {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var task = executor.submit(() -> send(trialId, question));
            try {
                return task.get(95, TimeUnit.SECONDS);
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

    /** 以试次编号作为幂等键发起新会话，完整解码后再读回问答对账。 */
    private AgentReply send(String trialId, String question) throws IOException, InterruptedException {
        String body = JSON.writeValueAsString(Map.of("question", question, "requestId", trialId));
        var builder = request("/api/ask");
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
            AgentReply reply = decodeStream(new ByteArrayInputStream(data));
            return reply.error() == null ? reconcile(reply, question, trialId) : reply;
        }
    }

    /** 读回不一致时保留原回答供人工核实，绝不生成通过结论。 */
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

    /** 先对账会话，再核验本次请求与制品。缺密钥、错版或回放只能作探索。 */
    private AgentTrace verify(AgentReply reply,String question,String trial) throws InterruptedException {
        var t=diagnostics(reply.trace()).classify(simulation);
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

    /** v2 协议按 UTF-8 字节长度分帧，避免不同字段组合产生相同消息。密钥与 HTTP 通道口令分离。 */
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

    /** 读取非负诊断计数，缺报保留为空。 */
    private Long number(JsonNode n,String key) {
        return n.path(key).isIntegralNumber() && n.get(key).asLong()>=0?n.get(key).asLong():null;
    }

    /** 仅读取授权诊断中的用量列，不回传预览正文。诊断异步到达不影响回答对账。 */
    private AgentTrace diagnostics(AgentTrace t) throws InterruptedException {
        String state="未到达";
        if (channelKey.length()<32) return t;
        try {
            var req=request("/api/diagnostics/turns/"+t.turnId()).timeout(Duration.ofSeconds(2)).GET().build();
            for(int i=0;i<3;i++) {
                if (i>0) Thread.sleep(100L*i);
                var res=client.send(req,HttpResponse.BodyHandlers.ofByteArray());
                if (res.statusCode()!=200) {state="诊断 HTTP "+res.statusCode();break;}
                for(var row:JSON.readTree(res.body())) {
                    if (!t.turnId().equals(row.path("turn_id").asText())
                            || !t.sessionId().equals(row.path("session_id").asText())
                            || t.attemptNo()!=row.path("attempt_no").asInt()) continue;
                    int calls=row.path("model_calls").asInt(), reported=row.path("usage_count").asInt();
                    Long input=number(row,"input_tokens"),output=number(row,"output_tokens");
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

    /** 两条消息必须同属本轮本次尝试，且角色、问题与答案逐一相符。 */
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

    /** 以空行作为事件边界，验证完整事件流，只采信一次 done 中的最终答案。 */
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
        if (answer == null || !event.isEmpty() || !data.isEmpty()) {
            return AgentReply.error("事件流未完整结束", trace);
        }
        if (answer.isBlank()) {
            return AgentReply.error("未收到有效回答", trace);
        }
        return new AgentReply(answer, trace, null, false, evidence);
    }
}
