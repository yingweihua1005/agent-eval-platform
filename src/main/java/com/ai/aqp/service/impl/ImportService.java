package com.ai.aqp.service.impl;

import static com.ai.aqp.exception.EvaluationException.*;
import com.ai.aqp.codec.PlanCodec;
import com.ai.aqp.dto.*;
import com.ai.aqp.service.AssetService;
import com.ai.aqp.service.CaseValidator;
import com.fasterxml.jackson.databind.*;
import jakarta.validation.Validator;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 两步导入。预检无副作用，确认时按文件内容和既有来源重新计算，避免覆盖人工修订。 */
@Service
@RequiredArgsConstructor
public class ImportService {
    private static final Set<String> FIELDS = Set.of("external","q","tokens","avoid","need","ban",
            "intent","basis","initial","tags","risk","turns","tool","end","category","evidence","weights");
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Validator validator;
    private final CaseValidator rules;
    private final AssetService assets;

    private final CollectionService collections;
    private final com.ai.aqp.repository.StandardRepository standards;
    private final com.ai.aqp.repository.ProjectRepository project;

    /** 预检与确认共用文件、目标和格式，确认时额外提交预检摘要。 */
    public record Input(String text,String digest,@jakarta.validation.Valid Workflow.Destination target,
                        @jakarta.validation.constraints.Pattern(regexp="AUTO|JSON|JSONL") String format) {
        /** 兼容未显式区分 JSON 和 JSONL 的旧请求。 */
        public Input(String text,String digest,Workflow.Destination target) { this(text,digest,target,null); }
    }
    /** 记录单行解析结果和去重标识，错误行不生成可执行用例。 */
    public record Row(int line, String status, String reason, CaseSpec spec, String sourceKey) {}
    /** 将预检摘要、逐行结论与实际新增用例分开返回。 */
    public record Batch(String digest, List<Row> rows,List<CaseItem> created) {}

    /** 对规范化文本生成稳定摘要，用于来源识别和提交核对。 */
    private static String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 去除字段首尾空白，缺失字段按空串处理。 */
    private static String str(JsonNode row,String name) { return row.path(name).asText("").strip(); }
    /** 按给定分隔规则拆分旧格式判据并过滤空项。 */
    private static List<String> parts(String text, String sep) {
        return Arrays.stream(text.split(sep)).map(String::strip).filter(s->!s.isBlank()).toList();
    }

    /** 数组中的判据逐项保留逗号和换行，仅旧版字符串按分隔符拆分。 */
    private static List<String> terms(JsonNode node,String field,String separators) {
        JsonNode value=node.path(field);
        if (!value.isArray()) return parts(str(node,field),separators);
        var entries=new ArrayList<String>();
        for (JsonNode x:value) {
            if (!x.isTextual()) throw invalid("判据数组应为字符串 "+field);
            entries.add(x.textValue());
        }
        return entries;
    }

    /** 无上下文的历史题与导出后空上下文等价。人工创建和文件导入使用相同身份规则。 */
    private static String canonical(CaseSpec spec) {
        var c=spec.context();
        if (c==null) c=new CaseContext("","","","","","");
        else c=new CaseContext(clean(c.external()),clean(c.initial()),clean(c.intent()),
                clean(c.tags()),clean(c.basis()),clean(c.risk()));
        return hash(PlanCodec.encode(new CaseSpec(spec.question().strip(),spec.must(),spec.forbid(),spec.gold(),c,spec.criteria())));
    }

    /** 将可空上下文字段统一为去除首尾空白的字符串。 */
    private static String clean(String value) { return value==null?"":value.strip(); }

    /** 按字段白名单解析单轮用例，校验语义规则、权重和文本约束。 */
    private CaseSpec parse(JsonNode row) {
        if (!row.isObject()) throw invalid("需要 JSON 对象");
        row.fields().forEachRemaining(f -> {
            if ("criteria".equals(f.getKey()) && f.getValue().isObject()) return;
            if ("weights".equals(f.getKey()) && f.getValue().isArray()) return;
            boolean terms = Set.of("tokens","avoid","need","ban").contains(f.getKey()) && f.getValue().isArray();
            if (!FIELDS.contains(f.getKey()) || !(terms || f.getValue().isTextual())) throw invalid("不支持字段或类型 "+f.getKey());
        });
        // 单轮适配器不能悄悄丢弃多轮、工具约束或业务终态。
        for (String key : List.of("turns","tool","end")) {
            if (!str(row,key).isEmpty()) throw invalid(key+" 需要扩展适配器，未导入");
        }
        var ctx = new CaseContext(str(row,"external"),str(row,"initial"),str(row,"intent"),
                str(row,"tags"),str(row,"basis"),str(row,"risk"));
        var need = terms(row,"need","\\R");
        var ban = terms(row,"ban","\\R");
        // 导入文件的 evidence 是“是否强制有据”的字符串开关。实际知识正文来自 Agent 执行时的 done 帧。
        String evidence = str(row,"evidence");
        if (!Set.of("","true","false").contains(evidence)) throw invalid("evidence 应为 true 或 false 字符串");
        String category = str(row,"category");
        List<Integer> weights=null;
        if (row.has("weights")) {
            if (!row.get("weights").isArray() || need.isEmpty()) throw invalid("weights 需要必须行为和整数数组");
            weights=new ArrayList<>();
            for(var weight:row.get("weights")) {
                if(!weight.isInt()) throw invalid("权重必须是整数");
                weights.add(weight.intValue());
            }
        }
        GoldStandard gold = need.isEmpty() && ban.isEmpty() && category.isEmpty() && !"true".equals(evidence)
                ? null : new GoldStandard(category.isEmpty() ? "GENERAL" : category,need,ban,Boolean.parseBoolean(evidence),weights);
        Criteria criteria=null;
        if(row.has("criteria")) {
            try { criteria=PlanCodec.decode(row.get("criteria").toString(),Criteria.class); }
            catch(IllegalStateException e) { throw invalid("高级判据结构或类型不正确"); }
        }
        var s = new CaseSpec(str(row,"q"),terms(row,"tokens","[,，\\n]"),
                terms(row,"avoid","[,，\\n]"),gold,ctx,criteria);
        var violations = validator.validate(s);
        if (!violations.isEmpty()) throw invalid("字段缺失或超限 "+violations.iterator().next().getPropertyPath());
        rules.checkRules(s);
        return s;
    }

    /** 严格解析批次，结合库内修订和文件内重复项逐行标记新增、重复、冲突或错误。 */
    public Batch preview(Input input) {
        if (input.text()==null || input.text().isBlank() || input.text().getBytes(StandardCharsets.UTF_8).length>1000000)
            throw invalid("文件不能为空或超过 1 MB");
        String text = input.text().replaceFirst("^\uFEFF","").strip();
        List<JsonNode> data = new ArrayList<>();
        var reader = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
        // 文件格式是契约的一部分。自动识别只接受一行一个完整对象的旧版 JSONL。
        String format=java.util.Objects.requireNonNullElse(input.format(),"AUTO");
        try {
            if ("JSONL".equals(format)) throw new java.io.IOException("逐行读取");
            JsonNode root = reader.readTree(text);
            if (root.has("cases")) {
                root.fieldNames().forEachRemaining(k->{
                    if (!Set.of("cases","schemaVersion").contains(k)) throw invalid("模板外层不支持字段 "+k);
                });
                if (!"2.2".equals(root.path("schemaVersion").asText()) || !root.get("cases").isArray())
                    throw invalid("模板版本应为 2.2，cases 应为数组");
                root = root.get("cases");
            }
            if (root.isArray()) root.forEach(data::add);
            else data.add(root);
        } catch (java.io.IOException ex) {
            if ("JSON".equals(format) || text.startsWith("[") || text.startsWith("{\n") || text.startsWith("{\r"))
                throw invalid("JSON 文件结构损坏，请修正外层结构后重新预检");
            for (String line : text.split("\\R")) {
                if (data.size()>=500) throw invalid("文件超过 500 行");
                if (line.isBlank()) continue;
                try {
                    var row=reader.readTree(line);
                    if (!row.isObject() || row.has("cases") || row.has("schemaVersion"))
                        throw invalid("JSONL 每行只能是一道用例，不能嵌入模板");
                    data.add(row);
                } catch (java.io.IOException e) {
                    if (!"JSONL".equals(format) || line.strip().matches("[{}\\[\\],]+"))
                        throw invalid("无法解析文件，请检查 JSON 结构或显式选择 JSONL");
                    data.add(null);
                }
            }
        }
        if (data.isEmpty() || data.size()>500) throw invalid("单次允许 1–500 条");
        var seen = new HashMap<String,String>();
        var rows = new ArrayList<Row>();
        // 一次装入本项目来源和人工修订，不对每一行重复查库。
        for (var entry:standards.list()) {
            CaseSpec prior=entry.item().spec();
            String digest=canonical(prior);
            seen.putIfAbsent(digest,digest);
            if (prior.context()!=null && prior.context().external()!=null && !prior.context().external().isBlank())
                seen.putIfAbsent(hash("external/"+prior.context().external()),digest);
        }
        for (JsonNode node : data) {
            int line = rows.size()+1;
            try {
                if (node==null) throw invalid("JSON 行格式错误");
                CaseSpec spec = parse(node);
                String digest = canonical(spec);
                // 有外部编号时优先按来源识别同题改写，未提供编号时按规范化内容去重。
                String key = spec.context().external().isBlank() ? digest : hash("external/"+spec.context().external());
                String old = seen.computeIfAbsent(key,k->db.queryForList(
                        "SELECT content_hash FROM aqp_import_line WHERE source_key=?",String.class,k)
                        .stream().findFirst().orElse(null));
                seen.putIfAbsent(key,digest);
                String state = old==null ? "NEW" : old.equals(digest) || seen.containsKey(digest) ? "DUPLICATE" : "CONFLICT";
                rows.add(new Row(line,state,old==null?"可新增":state.equals("CONFLICT")?"同编号内容冲突":"已存在",spec,key));
            } catch (com.ai.aqp.exception.EvaluationException e) {
                rows.add(new Row(line,"ERROR",e.getMessage(),null,null));
            }
        }
        // 摘要同时绑定格式、文件、目标集合和逐行结论，任一项变化都要重新确认。
        return new Batch(hash(format+"/"+text+PlanCodec.encode(input.target())+PlanCodec.encode(rows)),rows,List.of());
    }

    /** 在项目锁内重新预检，只写入确认过的新增行，目标集合变动时整批回滚。 */
    @Transactional
    public Batch commit(Input input, UUID batchId) {
        project.lock();
        Batch batch = preview(input);
        if (!batch.digest().equals(input.digest())) throw conflict("文件或入库状态已变，请重新预检");
        var added = new ArrayList<CaseItem>();
        for (var row : batch.rows()) {
            if (!"NEW".equals(row.status())) continue;
            var item = assets.save(new CaseItem(null,0,row.spec()), UUID.randomUUID());
            try {
                db.update("INSERT INTO aqp_import_line VALUES(?,?,?,?,?)",row.sourceKey(),
                        hash(PlanCodec.encode(row.spec())),batchId.toString(),item.caseId().toString(),row.line());
            } catch (DuplicateKeyException ex) {
                throw conflict("并发导入，已回滚本批，请重新核对");
            }
            added.add(item);
        }
        collections.append(input.target(),added);
        return new Batch(batch.digest(),batch.rows(),added);
    }
}
