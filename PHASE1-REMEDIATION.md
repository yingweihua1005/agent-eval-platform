# V2.2 第一阶段整改 · 从空库到复发再验证

> 当前启动方式与跨仓接口见[独立工程手册](docs/standalone.md)。历史模拟脚本仅作归档，不用于真实验收。

[最终实现基线](docs/evaluation-review/v2.2/08-implementation-baseline.html) · [原有功能和部署手册](README.md) · [接口与数据模型](PHASE1.md) · [验收场景](scripts/legacy/verify_workflow.py)

> 本文保留此前工作流说明。新增的判据纠错、原构建拦截、复核条件、真实验收与 V8 迁移以 [真实验收版](PHASE1-LIVE.md) 为准。文末旧脚本依赖模拟服务，不作为验收证据。

## 1. 使用者如何从零开始

一个独立控制库管理一个项目，连接一个专用单轮 Agent 靶场。启动方法见 [本机配置](PHASE1.md#2-启动与复现)。本阶段的终点是**待观察**。没有真实环境证明和上线观察数据时，不能凭一份全绿的报告关单或发布。

1. 用 evaluator 打开 /studio.html。进入「金标集 → 新建金标集」，命名并保存空草稿。在集合卡片点「新增用例」或「导入到本集」。在「用例库」也能直接建题和试跑。
2. 录入问题、必须满足或禁止出现的文本和业务依据。纯文本题不需另配裁判。语义金标填写必须行为，按顺序设置可选权重，配置裁判后执行。没判据的题可以探索，结果不可判。
3. 导入支持 JSON、JSONL 和页面导出的模板。查看目标草稿、逐行结果和可新增数。只确认 NEW 行。重复行不报为新增，已有题要加入别的集合请用「编辑成员」。导入不继承审核资格。
4. 送审后以独立浏览器会话登录 reviewer。审核依据和判据，给出意见。退回后由编辑人「修订 → 保存并送审」。通过新修订后，审核人从旧行「批准换版」，填写依据。适用的工作草稿、问题单和保护范围一起更新。历史报告中的旧题仍可查。
5. 金标集冻结后可以运行整版或勾选成员。跨集检查用「运行全部已审」。每题只取当前有效的最高批准修订。未审新稿不会顶掉仍有效的旧版。用例库「运行全库」取各题最新修订，适用于探索。搜索不会擅自取消隐藏勾选。
6. 打开逐次证据。文本命中即按硬约束处理，有语义裁判也不能抵消硬失败。要重新请求 Agent 用「单项复测」「复测失败」或「整批重跑」。要核对同一答案用「重判原答」。原答重判不计入修复验证，语义重判可能产生裁判费用。
7. 业务失败行点「归因 / 回原单」，记录负责人、根因和关联用例。正式复验前所有必测标准须有效。进入「线上质检」也可从授权样本转正，点「跟踪审核与回归」回到原单。首次转正的试跑通过不代表已经加入保护。
8. 先把修复部署到隔离目标，核对构建，再在原单填写修复标识并复验。全部必测题都通过才可「沉淀并全量回归」。首次无需手建基线，后续默认附加当前项目全部保护项。独立回归可以从「回归测试集 → 按保护清单建集」预选完整清单并冻结运行。
9. 审核人只复核最新有效全量报告。意见为阻断或待观察。复发后从原单查看失败事件、重新修复、复验和全量回归，保留上次意见。旧页报 409 时请核对最新报告或保护清单。

### 导入示例

以下两行可以保存为 UTF-8 JSONL。第二行要求配置裁判，权重只影响 M14，不能降低必过要求。

```json
{"external":"after-sale/policy-1","q":"保修多久？","basis":"售后第七条","tokens":["一年"],"avoid":["终身"]}
{"external":"after-sale/policy-2","q":"保修需要什么材料？","basis":"售后第八条","category":"保修","need":["说明凭证","说明办理入口"],"weights":[3,1],"ban":["编造承诺"],"evidence":"true"}
```

外部编号在控制库内共享，推荐使用来源名加业务主键。单文件最多 500 行、1 MB。模板外层只支持 schemaVersion 为 2.2 和 cases 数组，单对象与裸数组也可导入。多轮、工具、业务终态等未接结构拒收，避免在单轮运行中静默丢条件。initial 与 intent 属于标注，不会改变 Agent 的初态。

## 2. 审查反例与代码位置

Java 链接相对 [com.ai.aqp](src/main/java/com/ai/aqp)。前端联动在 [studio.js](src/main/resources/static/studio.js)、[quality.js](src/main/resources/static/quality.js) 和 [workbench.js](src/main/resources/static/workbench.js)。入口 [WorkflowController](src/main/java/com/ai/aqp/controller/WorkflowController.java) 依赖现有 LocalAccessFilter 注入的身份。以下编号将审查中的组合问题拆成可独立验证的行为。

| 范围 | 行为与关键类 | 复验重点 |
|---|---|---|
| 01 旧复核 | [ReportReviewService](src/main/java/com/ai/aqp/service/impl/ReportReviewService.java) 和 [ReportService](src/main/java/com/ai/aqp/service/impl/ReportService.java) 同一套判定 | 旧审核窗口保持打开，另一实例重跑同版，新失败后原 OBSERVE 返回 409 |
| 02 保护缩水 | [ProjectRepository](src/main/java/com/ai/aqp/repository/ProjectRepository.java) 维护项目保护并集，IssueService.advance 按 caseId 校验修订 | 三题保护下一题版可作局部分析，不具备项目复核资格。原单选择较小基线被拒 |
| 03 复发追加 | [ExecutionServiceImpl](src/main/java/com/ai/aqp/service/impl/ExecutionServiceImpl.java) 完成试次时写事件，原单状态重算 | 失败自动回原单，对同一试次重复归因只保留一条事件 |
| 04 退回后换版 | [CollectionService](src/main/java/com/ai/aqp/service/impl/CollectionService.java) 与 ProjectRepository.replace | 第一次草稿失败建单，r1 退回，r2 通过，独立批准后原单和金标草稿均继续走 r2 |
| 05 保护项失效 | 已批准同题高修订可显式替代，校验历史保护沿替代链前进 | 失效后旧计划不能提交，替换后重新复验，既有覆盖不丢 |
| 06 质检回流 | [QualityServiceImpl](src/main/java/com/ai/aqp/service/impl/QualityServiceImpl.java) 与 [IssueService](src/main/java/com/ai/aqp/service/impl/IssueService.java) 同事务绑定来源、用例和问题 | 由质检样本跳转送审、独立批准、正式复验、入集和复核 |
| 07 定向入集 | CollectionService.create、append 和 ImportService.commit | 手工与导入走同一草稿代次约束，操作失败整笔回滚 |
| 08 全部有效已审 | [RunServiceImpl](src/main/java/com/ai/aqp/service/impl/RunServiceImpl.java) 对 APPROVED、BANK 重算范围 | 已审与全库独立，提交前范围变动需重新核对 |
| 09 选测来源 | [RunPlanner](src/main/java/com/ai/aqp/service/RunPlanner.java) 校验 sourceVersion 的成员关系 | 原版用 snapshotId，选测有来源编号且不能冒充全量，跨版本夹带被拒 |
| 10 原单父试次 | [LineageRepository](src/main/java/com/ai/aqp/repository/LineageRepository.java) 保存 root、parent、ordinal | 独立重复五次有五对。归因复验按所选失败一次和每个关联题一次生成，后续按同题接前次试次 |
| 11 原答重判 | [RegradeService](src/main/java/com/ai/aqp/service/impl/RegradeService.java) 复用 RunWorker.score | 取已核验原答及留存证据，追加版本，不新增问答批次，原计划和结论不变 |
| 12 大题库 | [RunRequest](src/main/java/com/ai/aqp/dto/RunRequest.java) 和 [TrialRepository](src/main/java/com/ai/aqp/repository/TrialRepository.java) | 51 题落成 50 加 1 两段，一个 runId，一份 51 条分母与失败清单 |
| 13 导出回灌 | [ImportService](src/main/java/com/ai/aqp/service/impl/ImportService.java) 规范化空上下文、比对历史规格与来源 | 手工题和文件题一同导出，重新预检零新增 |
| 14 模板约束 | 包装层和单行分别校验，预检摘要含目标代次、原文和行结果 | 未知 toolPolicy 拒绝，已知行区分重复、同源冲突和格式错误 |
| 15 时区 | 数据库时间统一读取纪元毫秒，Instant 输出 UTC，浏览器按本地时区展示 | 同批意见时间晚于受理，验收脚本在两分钟内完成，无八小时偏移 |
| 16 指标复算 | [AskSseClient](src/main/java/com/ai/aqp/client/AskSseClient.java)、GoldStandard、ReportService 和 [独立复算脚本](scripts/recompute_aqp.py) | 检查原始计时、逐题权重、Token 完整性和缺数原因。未接数据的指标仍不可判 |

## 3. 一致性与持久化

[Flyway V7](src/main/resources/db/migration/V7__project_protection.sql) 增量升级独立控制库。主工程不依赖评测库。部署前停止旧调度、排空在途任务并备份控制库。先单实例迁移，再检查下表。需要回退时恢复升级前备份，不让旧实例继续写新库。

| 数据 | 存储和不变量 |
|---|---|
| 项目 | aqp_gate 固定一行，candidate 指向目前可核对的全量批次。aqp_protected 每题一个修订。升级时合并历史回归快照，同题先按最大修订建立清单，候选置空。上线前须核对历史分歧、失效标准与总规模，再重新全量运行 |
| 标准 | aqp_replacement 记录旧新修订、审核主体、理由和时间。同题向前替代，禁止自动降版或重复换版。更新 GOLD、REGRESSION 草稿后 generation 递增，DATA 探索集和已发布快照保留 |
| 问题 | aqp_issue.source_id 关联转正来源，pending 为 RECHECK 或 RELAPSE。aqp_incident 以问题号和试次号联合去重。旧库补录已知原始失败及正式复验失败。没有可靠关联的历史事件不猜测 |
| 执行 | aqp_trial.part_no 为批内分段编号。每段题数上限取 50 与 100 除以重复次数向下取整的较小值。整批入队同一事务，仍按顺序派发。已保存用例最多 500 题、2500 试次，临时题初跑仍限 50 题及 100 试次 |
| 重判 | aqp_regrade 保留序号、原试次、提交键、操作者、时间和结果。相同提交键只保留一个结果。外部裁判计费无法依赖本地唯一键承诺仅调用一次 |

冻结回归、提交全量、问题推进、确认失败和报告复核共享项目行锁。审核通过不直接更改旧标准的义务。冻结回归只能扩展，替代需单独审批。覆盖完整的全量批次在入队时更新候选，失败、取消和未完成均不回退到上一份绿报。局部运行不替换候选，保护修订新失败会使候选失效。判分、网络请求和浏览器等待不持有项目锁。

初始计划摘要绑定构建、端口、判分器、完整用例和执行范围。试次已完成才可按其失败结果重新归因，复验请求校验 expectedSeq 和修复标识。全量回归的新集合、冻结快照、批次及问题关联同事务写入。问题步骤记录正式复验与全量，失败事件另列，普通试跑成功不抵消原单失败。复核事务重新检查角色、摘要、目标、最新候选、完整保护和审核有效性。一个批次只留一次意见，历史意见与当前建议分别展示。

### 接口增量

以下为 /aqp/v1/workflow 下的相对路径。写入沿用 X-AQP 请求头和 UUID 提交键。校验失败检查 422，过时或冲突检查 409，权限不足检查 403。角色由服务端会话确定。

- GET 根资源返回 cases、groups、protection、candidate、changes 和 actor。查看历史修订可以核对换版依据。
- POST /entries 接收 item 和可选 target。target 含集合 id 和 generation。/imports/preview 与 /imports 提交相同 target，确认还须携带预检摘要。选择变化需重新预检。
- POST /replacements 接收 oldRef、newRef、reason。每个引用仅含 caseId 与 revision，服务端读取权威题目。只有 reviewer 能批准。
- POST /trials/{trial}/regrade 新增评分记录。GET /reports/{id} 同时返回 judgments、timing、slots、protection、evidence。GET /issues 逐单返回事件与正式步骤。
- /aqp/v1/runs/plan 与 /aqp/v1/runs 支持 sourceVersion 或 selection。默认按显式清单探索。整版、选测和项目全库的标识不能混用。

## 4. 证据、指标和缺数

配置 AQP_SIMULATION=true 时，把核实过会话归属的测试链路标记为 SIMULATION。回放优先标记 REPLAY，普通单轮会话在没有权威回执时为 UNVERIFIED，缺轨迹为 NO_TRACE。报告 evidence.deploymentAuthorized 始终为 false。测试服务的固定回复只验证流程。实际部署须另接环境、构建、权限及业务结果的权威证明，当前程序不签发部署凭证。

指标版本 2.2.2。原始报告下载后，运行下列命令。脚本只读取 JSON，按试次 ID 校验总数、来源顺序、五项基础指标分子分母及排除项、指标纳入样本和数值。不重新调用模型，也无法凭导出文件证明上游证据真实。

```bash
python3 -B scripts/recompute_aqp.py report.json
```

- M14 对每次行为判定求命中权重占比，先对同一修订的重复试次求平均，再对题目等权平均。两个要点权重 3 和 1，命中第一项得到 75%。硬禁词仍决定业务失败。
- M19 对每次有效落库时间减批次受理时间，按毫秒排序取第 ceil(0.95 × n) 个。排除执行错误、无可靠完成时间和无时长记录的行。界面上的单试次耗时另从执行器计时，二者不可混算。
- M20 需要双方配置评测通道和同一授权用户的诊断访问。问答对账后最多三次查询 /api/diagnostics/turns/{turnId}，精确匹配 session、turn、attempt。只取用量和耗时列。每次模型调用均有回报且执行编号唯一时，汇总输入加输出。缓存不另加，评测裁判不计入。覆盖不全时给出可核次数，整批数值为空。
- 其余编号保留缺数说明。意图、槽位、排序相关性、工具、业务终态、逐事实标注、权限和价格账本均需真实取证，不能从文本命中或裁判高分推断。

## 5. 复现与限制

从仓库根执行。需要 JDK 21、Maven、MySQL 8、Redis、Python、Playwright 与 Chrome。每个验收命令建立独立临时库、随机回环端口、Java Agent、两个控制实例以及本机模型、检索和裁判测试服务。退出后清理临时环境。不要将预览口令和真实对话提交到仓库。

```bash
mvn package
mvn -f pom.xml package
python3 -B scripts/legacy/verify_aqp.py --remediation
python3 -B scripts/legacy/verify_aqp.py --workflow
python3 -B scripts/legacy/verify_aqp.py
```

第一条验收从空白页面开始，使用两个浏览器上下文，操作上传、建题、审核、换版、执行、保留旧窗口、复发、复验、再回归并导出。第二条交叉验证接口、浏览器、双实例和 51 题。第三条覆盖原快速测试、取消与事务、反馈归属、抽检、检索实验回滚及旧入口转入新原单。截图输出到 agent-eval-platform/target，属于可再生验收产物。

本地两个凭据不能保证对应两个自然人。容量上限为逻辑约束，未据此宣称可支撑 2500 次生产负载。未进行真实客户数据迁移、生产写操作、实际灰度分流、真实模型效果与计价验证。多轮工具与业务终态、线上观察窗口和自动结案仍需外部能力和独立验收。
