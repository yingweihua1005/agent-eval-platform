package com.ai.aqp.client;

import com.ai.aqp.codec.EvaluationWire;
import com.ai.aqp.config.AqpProperties;
import com.ai.aqp.dto.AgentTrace;
import com.ai.aqp.service.ExecutionService.Task;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import static com.ai.aqp.exception.EvaluationException.conflict;

/** AICS-EVAL/1 回环适配器。每次调用独立登录，不在进程内缓存令牌或试次。 */
@Component
public class AicsClient {
    private final AqpProperties cfg;
    private final Environment env;
    private final org.springframework.jdbc.core.JdbcTemplate db;
    private final boolean enabled;
    private final String key;
    private final String channel;
    private final String keyId;
    private final long tenant;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    /**
     * 选择唯一部署协议，校验 AICS 专用配置，禁止回退旧接口。
     * @param cfg 服务端白名单和专用登录配置
     * @param env 仅从部署配置读取密钥与目标身份
     * @param db 核对当前控制库真实项目编号
     */
    public AicsClient(AqpProperties cfg, Environment env, org.springframework.jdbc.core.JdbcTemplate db) {
        this.db = db;
        this.cfg = cfg;
        this.env = env;
        String protocol = env.getProperty("AQP_AGENT_PROTOCOL", "agent-learning");
        enabled = EvaluationWire.PROTOCOL.equals(protocol);
        if (!enabled && !"agent-learning".equals(protocol)) {
            throw new IllegalArgumentException("未知评测协议");
        }
        key = setting("SIGNING_KEY");
        channel = setting("CHANNEL");
        keyId = setting("KEY_ID");
        tenant = enabled ? Long.parseLong(setting("TENANT_ID")) : 0;
        if (enabled) {
            if (tenant <= 0 || cfg.agentUser().isBlank() || !cfg.build().matches("[0-9a-f]{64}")
                    || !channel.matches("[!-~]{32,256}") || channel.equals(key)
                    || !env.getProperty("AQP_COMPARE_TARGETS", "").isBlank()
                    || env.getProperty("AQP_SIMULATION", Boolean.class, false)
                    || env.getProperty("AQP_DB_NAME", "aqp_control").equals("aqp_control")) {
                throw new IllegalArgumentException("需配置独立控制库、真实目标及专用评测账号");
            }
            setting("PROJECT_KEY");
            setting("TARGET_KEY");
            setting("PRINCIPAL_REF");
            setting("ENVIRONMENT");
            EvaluationWire.sign("manifest", keyId, "", key);
        }
    }

    /**
     * 读取部署专用字段，缺失时不输出内容。
     * @param suffix 环境变量后缀
     * @return 已配置值，旧协议为空
     */
    private String setting(String suffix) {
        if (!enabled) {
            return "";
        }
        String value = env.getProperty("AQP_AICS_" + suffix);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("缺少 AQP_AICS_" + suffix);
        }
        return value;
    }

    /**
     * 未配置单独批准的裁判目标时，禁止行为金标外发。
     * @param url 运行环境当前的完整裁判地址
     * @return 是否明确授权此地址
     */
    public boolean judgeAllowed(String url) {
        return enabled && url!=null && !url.isBlank() && url.equals(env.getProperty("AQP_AICS_JUDGE_URL"));
    }

    /** @return 是否仅允许客服平台协议 */
    public boolean enabled() {
        return enabled;
    }

    /**
     * 按原始字节验证签名，再解析受信字段。
     * @param data 回执或清单信封
     * @param kind 域标签
     * @return 已核签的内部 JSON
     * @throws IOException 格式错误或签名不合法
     */
    private JsonNode verify(JsonNode data, String kind) throws IOException {
        boolean manifest = "manifest".equals(kind);
        String raw = data.path(manifest ? "snapshot" : "receipt").textValue();
        if (raw == null || raw.getBytes(StandardCharsets.UTF_8).length > (manifest ? 65536 : 131072)
                || !keyId.equals(data.path("keyId").textValue())
                || !EvaluationWire.PROTOCOL.equals(data.path("protocol").textValue())
                || !EvaluationWire.matches(EvaluationWire.sign(kind, keyId, raw, key), data.path("proof").textValue())) {
            throw new IOException("认证失败");
        }
        JsonNode doc = json.readTree(raw);
        if (!EvaluationWire.PROTOCOL.equals(doc.path("protocol").textValue())
                || !cfg.build().equals(doc.path("build").textValue())
                || !setting("PROJECT_KEY").equals(doc.path("projectKey").textValue())
                || !setting("TARGET_KEY").equals(doc.path("targetKey").textValue())
                || !setting("ENVIRONMENT").equals(doc.path("environment").textValue())
                || !setting("PRINCIPAL_REF").equals(doc.path("principalRef").textValue())
                || !doc.path("grantVersion").isIntegralNumber() || !doc.path("grantVersion").canConvertToLong()
                || doc.path("grantVersion").longValue() < 1) {
            throw new IOException("目标或版本不匹配");
        }
        return doc;
    }

    /**
     * 有界读取指定回环端口，调用失败不记录请求或凭证。
     * @param path 内部生成的路径
     * @param token 已登录令牌，登录请求为空
     * @param body 仅登录或首次提交携带请求体
     * @param task 仅首次提交携带试次
     * @param deadline 单调时钟截止值，纳秒
     * @return 校验后的业务数据
     * @throws Exception 传输超时、协议拒绝或读取失败
     */
    private JsonNode call(String path, String token, Object body, Task task, long deadline) throws Exception {
        long left = Math.min(TimeUnit.SECONDS.toNanos(5), deadline - System.nanoTime());
        if (left <= 0) {
            throw new java.util.concurrent.TimeoutException();
        }
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + cfg.agentPort() + path))
                .timeout(Duration.ofNanos(left));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token).header("X-AQP-Channel", channel)
                    .header("X-AQP-Protocol", EvaluationWire.PROTOCOL);
        }
        if (task != null) {
            builder.header("X-AQP-Trial-Id", task.id().trialId()).header("X-AQP-Run-Id", task.id().runId())
                    .header("X-AQP-Manifest-Digest", EvaluationWire.digest(task.branch().environment().agent()));
        }
        if (body != null) {
            builder.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)));
        }
        var response = http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
        try (var stream = response.body()) {
            if (task != null) {
                String state = response.headers().firstValue("X-AQP-Acceptance").orElse("UNKNOWN");
                if ("NOT_ACCEPTED".equals(state) && response.statusCode() >= 400) {
                    throw new Rejected();
                }
                // 提交后无论响应头是否完整都以原试次核对，不读不可信的错误正文。
                return json.nullNode();
            }
            if (response.statusCode() != 200 && response.statusCode() != 202) {
                throw new IOException("客服接口拒绝");
            }
            int limit = 2 * 1024 * 1024;
            try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                var future = pool.submit(() -> stream.readNBytes(limit + 1));
                byte[] bytes;
                try {
                    bytes = future.get(Math.min(left, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                } finally {
                    future.cancel(true);
                }
                if (bytes.length > limit) {
                    throw new IOException("响应过大");
                }
                var root = json.readTree(bytes);
                if (!"AICS-0000".equals(root.path("code").textValue()) || !root.path("data").isObject()) {
                    throw new IOException("客服响应异常");
                }
                return root.get("data");
            }
        }
    }

    /** 事件帧与轮次不符时，不能降级成缺帧。 */
    private static final class CrossTurn extends IOException { }

    /**
     * 仅消费序号和终态，禁止以 delta 拼出评分内容。心跳不推进游标。
     * @param input 本次受控连接的事件流
     * @param turn 已绑定轮次号
     * @param cursor 跨连接连续序号，只归当前试次使用
     * @return 已确认的终态；断流或序号缺口返回空串，供只读续接
     * @throws IOException 读取失败或跨轮次帧
     */
    static String frames(java.io.InputStream input,String turn,java.util.concurrent.atomic.AtomicLong cursor) throws IOException {
        var json=new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        var line=new java.io.ByteArrayOutputStream();
        int budget=2*1024*1024;
        var source=new java.io.BufferedInputStream(input);
        while (budget-->0) {
            int ch=source.read();
            if (ch<0) return "";
            if (ch!='\n') {
                if (ch!='\r') line.write(ch);
                continue;
            }
            String text=line.toString(StandardCharsets.UTF_8);
            line.reset();
            if (!text.startsWith("data:")) continue;
            var frame=json.readTree(text.substring(5));
            if (!turn.equals(frame.path("turnId").asText())) throw new CrossTurn();
            String type=frame.path("type").asText();
            if ("heartbeat".equals(type)) continue;
            long seq=frame.path("seq").asLong(-1);
            if (seq<1) return "";
            if (seq<=cursor.get()) continue;
            if (seq!=cursor.get()+1 || !java.util.Set.of("status","delta","terminal").contains(type)) return "";
            cursor.set(seq);
            if ("terminal".equals(type)) {
                return json.readTree(frame.path("payload").asText()).path("status").asText();
            }
        }
        return "";
    }

    /**
     * 最多两次重连，超时保留独立终态核对预算。任何断开都不会重新提交。
     * @param token 当前主体凭证
     * @param turn 已获授权的轮次
     * @param deadline 单调时钟截止值
     * @return 终帧状态，空串表示仅可依赖终态查询
     * @throws InterruptedException 执行器失权或停机
     * @throws CrossTurn 不一致的终帧必须隔离
     */
    private String await(String token,String turn,long deadline) throws InterruptedException,CrossTurn {
        var cursor=new java.util.concurrent.atomic.AtomicLong();
        long stop=deadline-TimeUnit.SECONDS.toNanos(5);
        for (int attempt=0;attempt<3 && stop>System.nanoTime();attempt++) {
            var url=URI.create("http://127.0.0.1:"+cfg.agentPort()+"/api/turns/"+turn+"/events?after="+cursor.get());
            var request=HttpRequest.newBuilder(url).header("Authorization","Bearer "+token)
                    .header("Accept","text/event-stream").header("X-AQP-Channel",channel)
                    .header("X-AQP-Protocol",EvaluationWire.PROTOCOL)
                    .timeout(Duration.ofNanos(Math.max(1,stop-System.nanoTime()))).GET().build();
            try {
                var response=http.send(request,HttpResponse.BodyHandlers.ofInputStream());
                try (var stream=response.body()) {
                    if (response.statusCode()!=200) return "";
                    var task=new java.util.concurrent.FutureTask<>(()->frames(stream,turn,cursor));
                    Thread.startVirtualThread(task);
                    try {
                        var status=task.get(stop-System.nanoTime(),TimeUnit.NANOSECONDS);
                        if (!status.isBlank()) return status;
                    } finally {
                        task.cancel(true);
                    }
                }
            } catch (java.util.concurrent.ExecutionException e) {
                if (e.getCause() instanceof CrossTurn mismatch) throw mismatch;
            } catch (java.util.concurrent.TimeoutException timeout) {
                return "";
            } catch (IOException disconnected) {
                // 仅恢复读取；下一轮沿用已消费的连续游标。
                if (attempt<2) Thread.sleep(150L*(attempt+1));
            }
        }
        return "";
    }

    /** 明确未受理可安全终结，不产生额外派发。 */
    private static final class Rejected extends IOException { }

    /**
     * 登录后再次核对租户。
     * @param deadline 请求截止值
     * @return 当前操作专用令牌
     * @throws Exception 认证失败或未返回令牌
     */
    private String login(long deadline) throws Exception {
        if (!setting("PROJECT_KEY").equals(db.queryForObject("SELECT project_key FROM aqp_project",String.class))) {
            throw new IOException("评测项目与授权不一致");
        }
        var result = call("/api/auth/login", null, Map.of("tenantId", tenant, "username", cfg.agentUser(),
                "password", cfg.agentPassword()), null, deadline);
        String token = result.path("token").textValue();
        if (!result.path("tenantId").isIntegralNumber() || !result.path("tenantId").canConvertToLong()
                || result.path("tenantId").longValue() != tenant || token == null || token.isBlank()) {
            throw new IOException("登录校验失败");
        }
        return token;
    }

    /** @return 本次预检核签的清单原文，不可用时阻止执行 */
    public String manifest() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        try {
            var data = call("/api/evaluation/manifest", login(deadline), null, null, deadline);
            var profile = verify(data, "manifest");
            if (!"TRIAL".equals(profile.path("workspacePolicy").asText())
                    || !"OFF".equals(profile.path("memoryPolicy").asText())
                    || !"READ_ONLY".equals(profile.path("toolPolicy").asText())) {
                throw new IOException("隔离策略不符");
            }
            var available = new java.util.HashSet<String>();
            profile.path("capabilities").forEach(item -> available.add(item.asText()));
            if (!available.containsAll(java.util.List.of("SINGLE_TURN", "TRIAL_LOOKUP", "SIGNED_RESULT",
                    "GUARD_DECISION", "ROUTE_ACTION"))) {
                throw new IOException("缺少评测能力");
            }
            return data.get("snapshot").textValue();
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw conflict("客服评测目标不可达、授权失效或清单不匹配");
        }
    }

    /**
     * 派发一次后只读核账。恢复路径没有 POST 问答权限。
     * @param task 已冻结目标与问题
     * @param seconds 原执行或核账窗口剩余秒数
     * @param submit 是否拥有首次派发权
     * @return 已核实的答复或有明确类别的错误
     */
    public AgentReply execute(Task task, int seconds, boolean submit) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        String trial = task.id().trialId();
        try {
            String token = login(deadline);
            if (submit) {
                try {
                    call("/api/turns", token, Map.of("message", task.spec().question(),
                            "idempotencyKey", "aqp1-" + trial), task, deadline);
                } catch (Rejected rejected) {
                    return AgentReply.error("NOT_ACCEPTED", null);
                } catch (IOException uncertain) {
                    // 连接断开可能发生在提交之后，继续查询，不重发。
                }
            }
            int misses = 0;
            String terminal=null;
            String boundTurn=null;
            while (System.nanoTime() < deadline) {
                JsonNode ref;
                try {
                    ref = call("/api/evaluation/trials/" + trial, token, null, null, deadline);
                } catch (IOException unavailable) {
                    if (++misses >= 3) {
                        break;
                    }
                    Thread.sleep(300L * misses);
                    continue;
                }
                String id = ref.path("turnId").asText();
                if (!trial.equals(ref.path("trialId").textValue()) || !id.matches("[1-9][0-9]{0,18}")
                        || !task.id().runId().equals(ref.path("runId").textValue())
                        || !"ACCEPTED".equals(ref.path("acceptance").asText())) {
                    return AgentReply.error("EVIDENCE", null);
                }
                if (boundTurn!=null && !boundTurn.equals(id)) return AgentReply.error("EVIDENCE",null);
                boundTurn=id;
                String status = ref.path("status").asText();
                if (submit && terminal==null && ("PENDING".equals(status) || "RUNNING".equals(status))) {
                    terminal=await(token,id,deadline);
                    continue;
                }
                if (terminal!=null && !terminal.isBlank() && !terminal.equals(status)) {
                    return AgentReply.error("EVIDENCE",null);
                }
                if ("FAILED".equals(status) || "INTERRUPTED".equals(status)) {
                    return AgentReply.error("AGENT_FAILED", null);
                }
                if (!"SUCCEEDED".equals(status) || "PENDING".equals(ref.path("evidenceState").asText())) {
                    Thread.sleep(750);
                    continue;
                }
                var turn = call("/api/turns/" + id, token, null, null, deadline);
                var proof = call("/api/evaluation/turns/" + id + "/evidence?trialId=" + trial, token, null, null, deadline);
                if (!id.equals(turn.path("id").asText()) || !status.equals(turn.path("status").asText())
                        || !"READY".equals(proof.path("state").asText())) {
                    return AgentReply.error("EVIDENCE", null);
                }
                return checked(task, ref, turn.path("answer").textValue(), proof);
            }
        } catch (CrossTurn mismatch) {
            return AgentReply.error("EVIDENCE",null);
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        }
        return AgentReply.error("AGENT_UNKNOWN", null);
    }

    /**
     * 映射签名用量，不通过明细列表反推次数。分母未知或数值非法时排除。
     * @param facts 已核验执行事实
     * @return 本次执行的用量和覆盖状态，未提供时为空
     */
    static AgentTrace.Usage usage(JsonNode facts) {
        var u=facts.path("usage");
        var execution=facts.path("executionId").textValue();
        if (execution==null || !u.path("calls").isIntegralNumber() || !u.path("reported").isIntegralNumber()
                || !u.path("calls").canConvertToInt() || !u.path("reported").canConvertToInt()) return null;
        int calls=u.get("calls").intValue(), reported=u.get("reported").intValue();
        var state=u.path("state").asText();
        if (calls<0 || reported<0 || reported>calls) return null;
        if (calls==0 && !"NOT_APPLICABLE".equals(state)) return null;
        if (calls>0 && !(reported==calls?"COMPLETE":"PARTIAL").equals(state)) return null;
        Long input=amount(u.path("input")),output=amount(u.path("output"));
        if (reported>0 && (input==null || output==null)) return null;
        return new AgentTrace.Usage(execution,input,output,amount(u.path("cached")),calls,reported,null,null,state);
    }

    /**
     * 计量只接纳非负整数。
     * @param field 签名计量字段
     * @return 数值或缺失
     */
    private static Long amount(JsonNode field) {
        return field.isIntegralNumber() && field.canConvertToLong() && field.longValue()>=0 ? field.longValue() : null;
    }

    /**
     * 独立比对执行版本，缺少两边任意一项均不能用 MATCH 标志代替。
     * @param plan 冻结清单
     * @param facts 签名回执
     * @return 版本数据完整且一致
     */
    static boolean versionsMatch(JsonNode plan, JsonNode facts) {
        var guard=plan.at("/components/guardVersion");
        var prompt=plan.path("promptsDigest");
        return guard.isIntegralNumber() && guard.canConvertToLong() && guard.longValue()>=0
                && guard.equals(facts.at("/executionVersions/guardVersion"))
                && prompt.isTextual() && prompt.textValue().matches("[0-9a-f]{64}")
                && prompt.equals(facts.at("/executionVersions/mainPrompt"))
                && plan.path("grantVersion").equals(facts.path("grantVersion"))
                && "MATCH".equals(facts.path("versionState").textValue());
    }

    /**
     * 按原计划验证签名、答复和执行引用；重判复用同一判断。
     * @param task 冻结任务
     * @param ref 试次只读查询的绑定
     * @param answer 最终审核答复
     * @param proof 原始签名信封
     * @return 仅保存可重新验证的原答
     */
    private AgentReply checked(Task task, JsonNode ref, String answer, JsonNode proof) {
        try {
            var facts = verify(proof, "receipt");
            var snapshot = task.branch().environment().agent();
            String digest = EvaluationWire.digest(snapshot);
            for (String field : new String[]{"runId","trialId","turnId","sessionId","executionId","manifestDigest"}) {
                if (!ref.path(field).isTextual() || !ref.get(field).equals(facts.path(field))) {
                    throw new IOException("执行引用不符");
                }
            }
            if (!task.id().trialId().equals(facts.path("trialId").textValue())
                    || !task.id().runId().equals(facts.path("runId").textValue())
                    || !EvaluationWire.digest(task.spec().question()).equals(facts.path("questionDigest").textValue())
                    || !EvaluationWire.digest(answer).equals(facts.path("answerDigest").textValue())
                    || !digest.equals(facts.path("manifestDigest").textValue())
                    || !digest.equals(facts.path("admissionDigest").textValue())
                    || !versionsMatch(json.readTree(snapshot),facts)
                    || !facts.path("sessionId").asText().matches("[1-9][0-9]{0,18}")
                    || !facts.path("turnId").asText().matches("[1-9][0-9]{0,18}")
                    || !java.util.UUID.fromString(facts.path("executionId").textValue()).toString()
                        .equals(facts.path("executionId").textValue())
                    || !"SUCCEEDED".equals(facts.path("status").textValue())
                    || !Instant.parse(facts.path("expiresAt").asText()).isAfter(Instant.now())) {
                throw new IOException("原件不匹配");
            }
            var trace = new AgentTrace(ref.get("sessionId").asText(), ref.get("turnId").asText(),
                    0, false, usage(facts), "AICS", null);
            return new AgentReply(answer, trace, null, true, "", proof);
        } catch (Exception invalid) {
            return AgentReply.error("EVIDENCE", null);
        }
    }

    /**
     * 重读持久化原件，禁止仅凭 verified 布尔值放行。
     * @param task 原试次及计划
     * @param reply 已保存答复
     * @return 签名回执的内部事实，缺证时拒绝
     */
    public JsonNode facts(Task task, AgentReply reply) {
        try {
            var facts = verify(reply.aicsProof(), "receipt");
            if (!checked(task, facts, reply.answer(), reply.aicsProof()).verified()
                    || !facts.path("turnId").asText().equals(reply.trace().turnId())
                    || !facts.path("sessionId").asText().equals(reply.trace().sessionId())) {
                throw new IOException("原答校验失败");
            }
            return facts;
        } catch (Exception failure) {
            throw conflict("客服原件已失效或绑定不符");
        }
    }
}
