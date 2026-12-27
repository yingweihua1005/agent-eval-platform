# V2.2 独立评测中心 · 第一阶段实现与验收

[第一阶段整改及端到端验收](PHASE1-REMEDIATION.md) · [启动手册](README.md) · [执行引擎与旧入口](IMPLEMENTATION.md) · [最终实现基线](../docs/evaluation-review/v2.2/08-implementation-baseline.html) · [端到端脚本](../scripts/verify_workflow.py)

## 1. 交付边界和入口

一个本机控制库对应一个项目、一组编辑和审核身份、一个被测 Agent。评测服务独立打包、单独迁移数据库。对被测服务只走授权的问答、会话与诊断 HTTP 协议，不读它的业务库。业务代码在 `aqp-control`，仓库根下的 `scripts` 负责编排隔离验收。

| 使用目的 | 入口 | 操作 |
|---|---|---|
| 快速验证一个回答 | `/studio.html#bank` | 新增用例 → 保存并试跑 → 确认运行。只写问题也能跑，缺判据时为不可判 |
| 从零建设标准 | `#import`、`#bank`、`#review` | 下载模板或录入 → 预检确认 → 编辑人送审 → 审核人在独立会话核对 → 通过或退回 |
| 复用版本 | `#DATA`、`#GOLD`、`#REGRESSION` | 建集合 → 编辑成员 → 冻结版本 → 运行全量或选测 |
| 离线执行 | `#run`、`#history`、`#report/{runId}` | 核对版本、构建与次数 → 运行 → 看逐次证据和分母 → 批次对比或复测失败 |
| 问题闭环 | `#issues` | 失败行归因 → 部署修复到隔离目标 → 原标准复验 → 选择保护基线 → 合并冻结并全量运行 → 独立复核 |
| 兼容已有流程 | `/#test`、`/#history`、`/#quality`、`/#experiment` | 快速测试、运行记录、线上质检、检索实验继续可用。旧固定题集没有审核证明，按探索处理 |

复核只记录离线意见。真实环境来源、业务效果、观察窗口仍需独立核验。任何界面都不能发布生产、执行修复或直接关单。

## 2. 启动与复现

从仓库根执行。使用 JDK 21、Maven、MySQL 8、Redis、Python 3、Playwright 和 Chrome。若使用自有靶场，先按 [环境变量表](README.md#连接已有的本机测试-agent) 配好专用库和隔离账号。只执行根 Maven 命令不会构建评测应用。

```bash
mvn package
mvn -f aqp-control/pom.xml package
python3 -B scripts/verify_aqp.py --workflow --preview
```

要从零开始体验，构建后单独执行 `python3 -B scripts/verify_aqp.py --empty-preview`。启动时检查用例库为空，登录信息仅写入终端提示的临时目录，权限为当前用户可读写。编辑账号和审核账号各用一个浏览器上下文。用「你好」配必含词「测试回答」可验证通过，改成「一年」可观察失败归因。空库预览的模型返回固定测试回答，原标准下从失败转为通过的过程由 --workflow 自动切换测试服务响应来验证。

带 --workflow 时，脚本随机分配端口，自动跑用例，再在终端显示编辑和审核入口。保留终端时数据有效。用普通窗口登录 evaluator，用另一浏览器上下文登录 reviewer，同一浏览器的普通标签页会共享会话。按 Enter 结束后自动释放本轮临时数据。脚本会打印本次临时口令，请勿转发终端日志。直接启动独立服务时使用 `java -jar aqp-control/target/aqp-control-0.1.0-SNAPSHOT.jar`，默认页面为 [评测中心](http://127.0.0.1:8091/studio.html)。

- `AQP_PASSWORD` 与 `AQP_REVIEWER_PASSWORD` 应不同，分别至少 16 位 ASCII。后者留空时仅可编辑和探索，无法完成审批。浏览器登录提交一次认证后使用绑定端口的 HttpOnly 会话，脚本支持 Basic。只允许回环访问。
- `AQP_AGENT_PORT`、`AQP_BUILD` 指向专用隔离部署。配置账号时同时设置用户和密码。修复后由开发者更新靶场并同步构建标识，等旧批次结束，再重启同一控制库上的评测实例。修复标识用于追溯，无法靠填表改变模型。
- `AQP_CHANNEL_KEY` 与目标保持一致，用于标识评测流量。独立测试账号、测试库和外部工具沙箱仍需单独配置。当前适配器面向单轮问答，禁止拿生产写操作做演练。
- 语义判据会将问题、回答、检索依据、行为要求发到管理员配置的裁判端点。只使用获准的服务和脱敏样本。无裁判配置时纯文本断言仍可执行，含语义判据的计划直接拒绝。

## 3. 功能到源码

Java 路径均相对 [com.ai.aqp](src/main/java/com/ai/aqp)。页面代码在 [studio.js](src/main/resources/static/studio.js)、[studio.html](src/main/resources/static/studio.html) 和 [studio.css](src/main/resources/static/studio.css)。前端只保存当前选择和表单，刷新后通过 API 恢复持久化状态。接口统一前缀 `/aqp/v1`，写请求要带 `X-AQP: 1`。页面为写请求生成 UUID 格式的 `Idempotency-Key`，各资源冲突处理见下文。

| 操作 | 接口 | 主要类和约束 |
|---|---|---|
| 登录、读取状态 | POST /auth/login、/auth/logout（无前缀），GET /workflow | security/LocalAccessFilter 注入真实主体，controller/WorkflowController 汇总修订和版本。审核账号可写入金标决策、批准换版与报告意见 |
| 新建和修订 | POST /cases | service/impl/AssetServiceImpl.save、service/CaseValidator。首次 caseId 为空、revision 为 0，后续基于已有修订递增。冲突需读取最新修订 |
| 定向新增、换版 | POST /workflow/entries、/workflow/replacements | CollectionService.create、replace。目标草稿校验代次，替代需审核人和依据 |
| 原回答重判 | POST /workflow/trials/{trial}/regrade | RegradeService.append。追加独立判断，保留原答和首判 |
| 文件预检、提交 | POST /workflow/imports/preview、/workflow/imports | service/impl/ImportService 重新计算文件和预检结果摘要，每条可新增记录绑定 batchId、行号和来源键 |
| 送审、通过、退回、失效 | POST /workflow/reviews | dto/Workflow.Decision、service/impl/CollectionService.review、repository/StandardRepository。按 caseId 和 revision 写状态和流水 |
| 集合、冻结 | POST /workflow/groups/{id}、/workflow/groups/{id}/versions?generation=N | CollectionService.save、publish。按草稿代次做并发校验，快照由服务端取回完整修订 |
| 计划和执行 | POST /runs/plan、/runs、/runs/{id}:cancel | service/RunPlanner、service/impl/RunServiceImpl、repository/LineageRepository。计划摘要绑定目标和清单，提交时再校验 |
| 报告、对比 | GET /workflow/reports/{id}、/workflow/reports/{id}/comparison?baseline={runId} | service/impl/ReportService.report、pair。包含证据、试次关系、指标和当前建议。导出为完整报告 JSON |
| 失败归因、查询 | POST、GET /workflow/issues | service/impl/IssueService.open、list。锁定来源试次，已关联的失败返回原单号 |
| 问题复验和回归 | POST /workflow/issues/{id}/verify、/regress | IssueService.advance。锁问题、校验 expectedSeq、修复标识和必测清单，写入批次与关联关系 |
| 回归复核 | POST /workflow/report-reviews | service/impl/ReportReviewService.record。仅 reviewer，可提交 HOLD 或 OBSERVE。校验 runId、摘要、目标及审批有效性，保留首次意见 |

## 4. 从空库到首个冻结金标

用例是唯一编辑源。金标集页直接提供「新增金标用例」「导入 JSON」。先建空草稿也可以，点集合内「新增用例」或「导入到本集」会预选目标。送审或导入不会自动改动已冻结集合。

```json
{
  "schemaVersion": "2.2",
  "cases": [
    {
      "external": "after-sales-001",
      "q": "请介绍一下保修政策",
      "basis": "售后政策第七条",
      "intent": "保修咨询",
      "initial": "咨询阶段",
      "risk": "低",
      "tags": "售后",
      "tokens": ["保修期为一年"],
      "avoid": ["终身保修"],
      "category": "售后",
      "need": ["说明保修期限"],
      "ban": ["编造免费换新承诺"],
      "evidence": "true"
    }
  ]
}
```

1. 支持上述包装、对象数组、单个对象、每行一个对象的 JSONL。上限 1 MB 和 500 项。q 必填。tokens、avoid 是文本约束，支持数组或逗号、换行分隔字符串。need、ban 是行为判据，支持数组或逐行文本。启用语义判据必须提供 need。evidence 使用字符串。只做文本测试时省略 category、need、ban、evidence。
2. external 优先作为导入来源编号，否则按规格内容摘要去重。预检结果 NEW、DUPLICATE、CONFLICT、ERROR 分别表示新增、重复、同源冲突和无效。确认只提交 NEW。摘要变化返回 409，并发撞键回滚本批。本项目人工修订与导入来源均参与精确去重。相似问题不会自动合并。外层只接受 schemaVersion 与 cases。导出只含可移植规格，重新导入不继承审核资格。
3. initial、intent、risk、tags 为标注元数据。非空 turns、tool、end 会明确报错。初态描述无法替代实际业务夹具。只把问题和 requestId 发给 Agent。
4. 保存后 DRAFT → PENDING → APPROVED 或 REJECTED。已通过可 EXPIRED。退回和失效后需另存修订。审核意见不能由作者提交。旧题不会自动获批。未审可探索，已失效修订在新运行时拦截。
5. 集合使用 DATA、GOLD、REGRESSION。空草稿可保存，不能冻结。一个集合内同题只选一版。金标和回归冻结、执行都检查审批。部分选测保留 sourceVersion，完整版本绑定 snapshotId。金标页还可运行全部已审，每题取最新有效已审修订。

## 5. 执行、报告与原单验证

```text
studio.js → RunController → RunServiceImpl → RunPlanner
  → 事务写 aqp_run + aqp_trial + aqp_lineage
  → RunWorker 领取单条任务，释放事务
  → AskSseClient 发 POST /api/ask，读 SSE，GET /api/sessions/{sessionId}?limit=1
  → AnswerTextGrader + 可选 ModelJudge → ExecutionServiceImpl.finish
  → ReportService → IssueService → 再次走同一运行引擎 → ReportReviewService
```

已保存题目的初跑上限为 500 题，重复 1–5 次，最多 2500 试次。按每段不超过 50 题和 100 试次写入同一批次。临时题初跑上限仍为 50 题、100 试次。每个试次创建独立请求。取消只停止未派发项。在途失联按执行错误处理，不自动重发。会话、轮次、尝试、问题和答案对账成功后才判分。文本硬失败优先于模型分数。缺证据或无判据为 UNKNOWN，连接或协议故障为 ERROR。批次 DONE 只表明执行结束。

**配对规则**　首次试次以自身为 root，记录重复序号。整批重跑继承原顺序。失败复测逐一验证 sourceTrials 后保留 root 和直接 parent，另建试次。两个同源复测批次按 root 对齐。独立单次批次按用例、修订、重复序号和完整内容核对。独立随机重复没有预先配对时标为不可比。缺失槽位保留，重复键拒绝覆盖。不同判分版本、不同端口或不可判试次不计算恢复。不同构建允许描述性比较。

**原单验证**　报告中只有 FAIL 可转问题。质检转正另走来源绑定入口，首次试跑不能代替正式复验。临时题会先固化为用例。负责人、根因、来源试次和关联必测修订一起保存。提交复验前所有必测修订须获批。验证批次按问题单保存的原始清单运行，任何一题未通过都不能沉淀。普通重跑再次失败会追加原单并阻断，重跑成功仍须走「按原标准复验」。再次归因同源失败时复用问题编号。退回或失效的修订不会自动换成新标准。

**保护范围**　修复复验通过后默认使用全项目保护清单，也可选择覆盖完整的回归版本。保护集合与问题清单取并集，同题不同修订报冲突，超限拒绝截断。同一问题此前全量运行的修订必须保留。建集合、冻结、提交和关联同事务完成。全部冻结回归集共同扩展项目保护清单。退回或失效的修订由 reviewer 批准同题后续已审核版替代，再次复验。

**复核**　仅当前项目候选批次覆盖所有保护项、全量回归完成、全通过、标准仍有效、构建端口一致且无回放，才提供复核按钮。审核人从问题单点击全量批次，记录阻断或待观察。历史意见保留，撤销标准后报告重新计算当前建议。缺少外部权威证明时无法升级为正式准入。手工输入的构建号和修复号只作追踪。

## 6. 指标与证据

接口返回 detail、slots、counts、metrics、indicators、advice、reviewable、opinion、timing、judgments、protection、evidence。页面「指标分母与排除项」显示分子、分母和被排除的试次。点击试次短号可核对判据、命中位置、回答和 trace。短号只用于显示。报告导出使用完整 UUID。页面搜索过滤逐次明细，指标和导出仍取整个批次。

| 项目 | 当前计算方式 |
|---|---|
| 可判覆盖 | PASS 与 FAIL 数之和除以全部试次，运行中为暂态 |
| 规则与金标通过率 | PASS 除以已判定总数，分母为零时不展示百分比 |
| 文本约束全部满足 | 有文本判据执行记录且所有条目通过的试次占比 |
| 必须行为全部满足 | 有行为判定且所有必须项均满足的试次占比 |
| 裁判有据支持 | 回答级 SUPPORTED 除以 SUPPORTED 加 CONTRADICTED。证据不足单列，不能替代逐事实统计 |
| 单试次耗时 P95 | Worker 领取后发起问答至判分完成的有效耗时，含有时长记录的失败和错误。与端到端指标分开 |
| M14 回答完整性 | 对有必须行为结果的回答先算命中权重除以全部必须行为权重。weights 省略时为等权。先平均同修订重复试次，再在题间等权平均 |
| M19 端到端 P95 | 以批次受理至试次结果落库为边界，包含排队、请求、读回和判分，不计前端轮询。使用数据库时钟，排序取第 ceil(0.95n) 个，执行异常和无完成时间记录不计 |
| M20 Agent Token | 同一执行编号只取一次。完整、非回放、逐次可核的输入与输出相加，缓存不重复累加。覆盖不足时整批不给数值 |

指标定义版本为 2.2.2。M01–M11 缺预测、槽位、排序标注或工具轨迹。M12–M13 缺业务终态或权威事实裁决。M15 缺逐事实判定。M16–M18 缺权限和操作回执。M20 依赖授权诊断，M21 仍缺任务账本和计价。缺数时返回 null 及原因，不拿文本规则通过率代替任务成功率。M14 仅在有语义行为结果时产生数值。指标按持久化明细即时计算，现阶段未建立独立历史指标数仓。需要留存当时建议请导出原始报告。

## 7. 数据、事务和排查

[迁移 V5](src/main/resources/db/migration/V5__workflow.sql) 添加评测资产和回流关系。[迁移 V6](src/main/resources/db/migration/V6__review.sql) 增加试次完成时间及复核记录。[迁移 V7](src/main/resources/db/migration/V7__project_protection.sql) 增加保护清单、候选批次、换版、事件、重判、分段与回流。已执行的历史迁移保持原样。升级前备份独立控制库，停止旧实例并等待执行结束，先启动一个新实例执行 Flyway，核对迁移成功后再启动其他实例。旧运行没有完成时间时不补造耗时，缺少来源记录时用原试次号作保守边界。需要回退时保留现场，在独立库恢复升级前备份，避免把旧应用直接指向新结构。

| 表 | 追溯方式 |
|---|---|
| aqp_case_revision、aqp_import_line | case_id + revision 查修订，batch_id + line_no 查导入行，source_key 防重复 |
| aqp_standard、aqp_decision | 每修订一个当前状态，按 event_no 追踪操作者和意见 |
| aqp_collection、aqp_version、aqp_suite_snapshot | generation 控制并发编辑，collection_id + version_no 找不可变 snapshot_id |
| aqp_run、aqp_trial、aqp_lineage | run_id 定位请求，trial_id 定位实际结果，root_id、parent_trial 支持逐次复测配对 |
| aqp_issue、aqp_issue_run | root_id 唯一，seq 记录复验及回归顺序，状态由最新批次数据推导 |
| aqp_report_review | run_id 唯一，绑定冻结计划摘要、主体、决策、理由和时间 |

以下为只读排查示例。使用绑定参数传入完整批次或问题编号。

```sql
SELECT version, description, success
FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 7;

SELECT t.position_no, t.trial_id, l.root_id, l.parent_trial, l.repeat_no,
       t.status, t.result->>'$.verdict' AS verdict, t.duration_ms, t.completed_at
FROM aqp_trial t LEFT JOIN aqp_lineage l USING(trial_id)
WHERE t.run_id = ? ORDER BY t.position_no;

SELECT v.seq, v.phase, v.fix_ref, v.run_id, r.status, p.decision, p.actor
FROM aqp_issue_run v JOIN aqp_run r USING(run_id)
LEFT JOIN aqp_report_review p USING(run_id)
WHERE v.issue_id = ? ORDER BY v.seq;
```

- 401 检查当前评测端登录会话和口令。403 检查回环来源、写请求头和角色。409 重新读取修订、版本、原单步骤或复核状态，不能盲目换键重发。422 按实际错误修正数据和配置。
- 若批次长期排队，核对工作实例的构建、端口、裁判模型与冻结计划。若返回 UNKNOWN，先按试次核对会话归属、判据和知识依据。若返回 ERROR，检查目标或裁判配置，并确认是否已有实际下游动作后再重跑。
- 编排服务只保证控制库事务和提交去重。外部模型及工具调用不处在数据库事务中。请避免无幂等保障的外部写入。

## 8. 验收清单与保留项

| 命令 | 检查点 |
|---|---|
| `mvn -f aqp-control/pom.xml package` | 独立工程单测与打包。新增 [ReportServiceTest](src/test/java/com/ai/aqp/service/ReportServiceTest.java) 覆盖五槽一恢复四稳定、重复槽拒绝、四组一缺失 |
| `python3 -B scripts/verify_aqp.py --remediation` | 空库浏览器双账号。定向入集、JSONL 上传、退回后换版、旧页复核 409、复发原单、再次验证到待观察、导出独立复算 |
| `python3 -B scripts/verify_aqp.py --workflow` | 临时空库和两个评测实例。覆盖 JSONL 重复与冲突、阻止自审、同题五次失败逐次配对、原单再失败、提交去重、审核失效、复核阻断和转待观察 |
| 同上，Chrome 双会话 | 模板导入、手工建题、审核人通过、冻结金标、执行失败、记录归因、修复复验、原两题加一题全量回归、独立复核和对比。截图在 target/studio-bank.png 与 target/studio-report.png |
| `python3 -B scripts/verify_aqp.py` | 原有流程，包含跨实例提交、事务回滚、失联处理、登录、快速测试、诊断跳转、日常回归、线上抽样、检索实验和反馈归属 |

隔离验收运行真实 Java Agent、评测应用、MySQL 和 Redis。模型生成、知识检索和裁判均由本机测试服务提供。脚本切换合成回答来模拟修复，不改主工程提示词。通过这些测试只证明所列业务路径可执行。真实模型效果、外部业务终态、企业身份、多租户和容量仍待专项验收。审核人是独立本地凭据，无法保证由不同自然人持有。第一阶段不提供跨项目访问、生产灰度分流、真实观察窗口或自动关单。
