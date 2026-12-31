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

/**
 * 解析批量导入文件，逐行预检并在确认后写入有效的新用例。
 *
 * <p>两步导入。预检无副作用，确认时按文件内容和既有来源重新计算，避免覆盖人工修订。</p>
 */
@Service
@RequiredArgsConstructor
public class ImportService {
    /** 导入文件允许出现的用例字段。 */
    private static final Set<String> FIELDS = Set.of("external","q","tokens","avoid","need","ban",
            "intent","basis","initial","tags","risk","turns","tool","end","category","evidence","weights");
    private final JdbcTemplate db;
    private final CaseCatalog catalog;
    private final ObjectMapper json;
    private final Validator validator;
    private final CaseValidator rules;
    private final AssetService assets;

    private final CollectionService collections;
    private final com.ai.aqp.repository.StandardRepository standards;
    private final com.ai.aqp.repository.ProjectRepository project;

    /**
     * 批量导入的文件内容与确认信息。
     *
     * <p>预检与确认共用文件、目标和格式，确认时额外提交预检摘要。</p>
     *
     * @param text 原始文件文本
     * @param digest 确认时提交的预检摘要
     * @param target 目标题集
     * @param format 文件格式
     */
    public record Input(String text,String digest,@jakarta.validation.Valid Workflow.Destination target,
                        @jakarta.validation.constraints.Pattern(regexp="AUTO|JSON|JSONL") String format) {
        /**
         * 构造批量导入的文件内容与确认信息。
         *
         * <p>兼容未显式区分 JSON 和 JSONL 的旧请求。</p>
         *
         * @param text 原始文件文本
         * @param digest 确认时提交的预检摘要
         * @param target 目标题集
         */
        public Input(String text,String digest,Workflow.Destination target) { this(text,digest,target,null); }
    }
    /**
     * 导入文件中一行的解析结果。
     *
     * <p>记录单行解析结果和去重标识，错误行不生成可执行用例。</p>
     *
     * @param line 文件行号
     * @param status 处理状态
     * @param reason 处理原因
     * @param spec 解析得到的用例内容
     * @param sourceKey 来源去重键
     */
    public record Row(int line, String status, String reason, CaseSpec spec, String sourceKey) {}
    /**
     * 批量导入的预检或提交结果。
     *
     * @param digest 文件与计划摘要
     * @param rows 每行的处理结果
     * @param created 实际新增的用例
     */
    public record Batch(String digest, List<Row> rows,List<CaseItem> created) {}

    /**
     * 对调用方给出的字符串按 UTF-8 字节计算 SHA-256，用于导入确认、内容比较和来源识别。
     *
     * @param text 已拼装的预检材料、用例内容或带前缀的外部编号
     * @return 导入内容的摘要
     */
    private static String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * 读取导入行中指定字段的文本。
     *
     * <p>去除字段首尾空白，缺失字段按空串处理。</p>
     *
     * @param row 导入行的 JSON 对象
     * @param name 要提取的字段名
     * @return 导入行中指定字段的文本
     */
    private static String str(JsonNode row,String name) { return row.path(name).asText("").strip(); }
    /**
     * 拆分按分隔符划分的非空条目。
     *
     * <p>按给定分隔规则拆分旧格式判据并过滤空项。</p>
     *
     * @param text 待拆分的词条文本
     * @param sep 用于拆分文本的正则表达式
     * @return 按分隔符划分的非空条目
     */
    private static List<String> parts(String text, String sep) {
        return Arrays.stream(text.split(sep)).map(String::strip).filter(s->!s.isBlank()).toList();
    }

    /**
     * 解析数组或文本格式的词条列表。
     *
     * <p>数组中的判据逐项保留逗号和换行，仅旧版字符串按分隔符拆分。</p>
     *
     * @param node 导入行的 JSON 对象
     * @param field 用例字段名
     * @param separators 允许使用的词条分隔符
     * @return 数组或文本格式的词条列表
     * @throws com.ai.aqp.exception.EvaluationException 使用数组形式的判据时，其中包含非字符串元素
     */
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

    /**
     * 生成用于比较用例内容的规范表示。
     *
     * <p>无上下文的历史题与导出后空上下文等价。人工创建和文件导入使用相同身份规则。</p>
     *
     * @param spec 评测用例，包含问题、文本规则和可选的金标与结构化判据
     * @return 用于比较用例内容的规范表示
     */
    private static String canonical(CaseSpec spec) {
        var c=spec.context();
        if (c==null) c=new CaseContext("","","","","","");
        else c=new CaseContext(clean(c.external()),clean(c.initial()),clean(c.intent()),
                clean(c.tags()),clean(c.basis()),clean(c.risk()));
        return hash(PlanCodec.encode(new CaseSpec(spec.question().strip(),spec.must(),spec.forbid(),spec.gold(),c,spec.criteria(),spec.profile(),spec.aics())));
    }

    /**
     * 清理导入字段中的文本。
     *
     * <p>将可空上下文字段统一为去除首尾空白的字符串。</p>
     *
     * @param value 待清理的字段内容
     * @return 去除两端空白的文本，空值转为空字符串
     */
    private static String clean(String value) { return value==null?"":value.strip(); }

    /**
     * 解析文件中一行对应的评测用例。
     *
     * @param row 导入行的 JSON 对象
     * @return 文件中一行对应的评测用例
     * @throws com.ai.aqp.exception.EvaluationException 用例结构、字段类型、必填内容、权重或扩展判据不符合导入格式时
     */
    private CaseSpec parse(JsonNode row) {
        if (!row.isObject()) throw invalid("需要 JSON 对象");
        row.fields().forEachRemaining(f -> {
            if (("aics".equals(f.getKey()) || "profile".equals(f.getKey()) || "criteria".equals(f.getKey())) && f.getValue().isObject()) return;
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
        // 仅提供文本断言或高级判据时不创建金标。声明了行为、类别或强制举证才启用语义判分，类别缺省为 GENERAL。
        GoldStandard gold = need.isEmpty() && ban.isEmpty() && category.isEmpty() && !"true".equals(evidence)
                ? null : new GoldStandard(category.isEmpty() ? "GENERAL" : category,need,ban,Boolean.parseBoolean(evidence),weights);
        Criteria criteria=null;
        if(row.has("criteria")) {
            try { criteria=PlanCodec.decode(row.get("criteria").toString(),Criteria.class); }
            catch(IllegalStateException e) { throw invalid("高级判据结构或类型不正确"); }
        }
        CaseSpec.Profile profile=null;
        if(row.hasNonNull("profile")){
            try { profile=PlanCodec.decode(row.get("profile").toString(),CaseSpec.Profile.class); }
            catch(IllegalStateException e) { throw invalid("用例维护信息结构或类型不正确"); }
        }
        var s = new CaseSpec(str(row,"q"),terms(row,"tokens","[,，\\n]"),
                terms(row,"avoid","[,，\\n]"),gold,ctx,criteria,profile,row.hasNonNull("aics")
                        ? PlanCodec.decode(row.get("aics").toString(),CaseSpec.Aics.class) : null);
        var violations = validator.validate(s);
        if (!violations.isEmpty()) throw invalid("字段缺失或超限 "+violations.iterator().next().getPropertyPath());
        if(profile!=null)catalog.validate(profile);
        rules.checkRules(s);
        return s;
    }

    /**
     * 预检文件格式与重复项。
     *
     * <p>严格解析批次，结合库内修订和文件内重复项逐行标记新增、重复、冲突或错误。</p>
     *
     * @param input 批量导入的文件内容与确认信息
     * @return 逐行检查结果和文件摘要
     * @throws com.ai.aqp.exception.EvaluationException 文件为空、超出大小或行数限制，或外层模板与选定格式不符时
     */
    public Batch preview(Input input) {
        if (input.text()==null || input.text().isBlank() || input.text().getBytes(StandardCharsets.UTF_8).length>1000000)
            throw invalid("文件不能为空或超过 1 MB");
        String text = input.text().replaceFirst("^\uFEFF","").strip();
        List<JsonNode> data = new ArrayList<>();
        var reader = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
        // 自动模式先按完整 JSON 解析，失败后仅在外层不像数组或多行对象时尝试逐行解析。显式 JSONL 直接走逐行分支。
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
        // 预载库内修订的内容摘要和外部编号。未命中的来源键仍会查导入记录，再把结果保存在本次预检的索引里。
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
                // 来源键首次出现时记为新增。已知来源若匹配原内容或库中已有该摘要，记为重复，其余同编号改写记为冲突。
                String state = old==null ? "NEW" : old.equals(digest) || seen.containsKey(digest) ? "DUPLICATE" : "CONFLICT";
                rows.add(new Row(line,state,old==null?"可新增":state.equals("CONFLICT")?"同编号内容冲突":"已存在",spec,key));
            } catch (com.ai.aqp.exception.EvaluationException e) {
                rows.add(new Row(line,"ERROR",e.getMessage(),null,null));
            }
        }
        // 摘要同时绑定格式、文件、目标集合和逐行结论，任一项变化都要重新确认。
        return new Batch(hash(format+"/"+text+PlanCodec.encode(input.target())+PlanCodec.encode(rows)),rows,List.of());
    }

    /**
     * 复核预检摘要并写入用例。
     *
     * <p>在项目锁内重新预检，只写入确认过的新增行，目标集合变动时整批回滚。</p>
     *
     * @param input 批量导入的文件内容与确认信息
     * @param batchId 写入新增行来源记录的批次编号，不用于直接重放上次导入结果
     * @return 实际导入的用例与逐行处理结果
     * @throws com.ai.aqp.exception.EvaluationException 预检后输入或库内状态变化，或并发导入发生冲突时
     */
    @Transactional
    public Batch commit(Input input, UUID batchId) {
        project.lock();
        Batch batch = preview(input);
        if (!batch.digest().equals(input.digest())) throw conflict("文件或入库状态已变，请重新预检");
        var added = new ArrayList<CaseItem>();
        for (var row : batch.rows()) {
            // 重复、冲突和错误行保留在返回的预检结果中，只有新增行写入题库并参与后续归集。
            if (!"NEW".equals(row.status())) continue;
            var item = assets.save(new CaseItem(null,0,row.spec()), UUID.randomUUID());
            try {
                db.update("INSERT INTO aqp_import_line(source_key,content_hash,batch_id,case_id,line_no) VALUES(?,?,?,?,?)",row.sourceKey(),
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
