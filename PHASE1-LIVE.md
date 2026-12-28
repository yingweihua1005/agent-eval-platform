# V2.2 第一阶段真实环境整改与技术实现

> 当前启动方式与跨仓接口见[独立工程手册](docs/standalone.md)。历史模拟脚本仅作归档，不用于真实验收。

> 本文记录前一轮实现。当前判分版本、回执、V9 迁移和指标口径见[最终整改技术手册](PHASE1-FINAL.md)。

适用 [最终实现基线](docs/evaluation-review/v2.2/08-implementation-baseline.html)。评测中心使用独立的 agent-eval-platform 仓库，独立编译、独立控制库。Agent 只接收用户问题和请求编号，不接收标准答案。生产发布、观察与关单仍由外部授权流程负责。新规则优先于旧演示手册。

## 1　运行和升级

1. 准备专用 MySQL 8 的 agent_learning、aqp_control 两个库，各用独立账号。准备隔离 Redis、知识服务、真实模型和仅用于验收的用户。沿用 [主工程运行说明](../agent-learning/README.md) 的模型、数据库及登录设置。真实调用会产生费用并向配置的模型发送问题、回答和裁判所需的证据，先确认语料允许外发。
2. 在两个仓库根目录各运行一次 `mvn -DskipTests package`。这两个指令只构建，历史测试包含模拟服务，本轮未执行。新建库时保留 Flyway 自动迁移。旧库先备份并清空在途任务，尤其是 gold-v1 计划，新判分器标识已升级为 gold-v2，旧队列不会自动改成新策略。
3. 在 Agent 和控制端进程中配置相同的 AQP_ISOLATED_ENV、AQP_RECEIPT_KEY、AQP_CHANNEL_KEY。环境名限 1–64 位英文字母、数字、下划线或连字符。两个密钥分别生成，均至少 32 字符，避免复用。通过受控启动环境注入，禁止放在前端、提交到仓库或打印。控制端 AQP_BUILD 应取实际启动的 Agent JAR 的 SHA-256，不取控制端包，不截断。可用下列命令在启动控制端前计算。

```bash
export AQP_BUILD="$(shasum -a 256 target/agent-learning-0.1.0-SNAPSHOT.jar | awk '{print $1}')"
```

4. Agent 开启 AGENT_DIAGNOSTICS_ENABLED、AGENT_KNOWLEDGE_ENABLED，配置 AGENT_KNOWLEDGE_URL、KB_CS_KEY、KB_CS_SECRET。AQP_REVIEW_USERS 填 Agent 实际解析后的用户标识，本次隔离账号对应 ltm- 前缀。AQP_PORT 指向控制端。控制端设置 AQP_AGENT_PORT、AQP_AGENT_USER、AQP_AGENT_PASSWORD、AQP_PASSWORD、AQP_REVIEWER_PASSWORD 和独立控制库配置。裁判用 AQP_JUDGE_URL、AQP_JUDGE_MODEL、AQP_JUDGE_KEY，实测使用 DeepSeek 官方 chat/completions 与 deepseek-flash。不要启用 AQP_SIMULATION。
5. 两个终端分别运行 `java -jar target/agent-learning-0.1.0-SNAPSHOT.jar` 和 `java -jar target/agent-eval-platform-0.1.0-SNAPSHOT.jar`。只在隔离回环环境启动。双实例验证时同构建实例使用相同控制库、账号、通道、目标和策略，监听不同端口。迁移发布时先停止旧队列，避免多个目标同时接管在线抽样。工作台为 /studio.html，旧首页保留快速测试和在线质检入口。
6. 空库先看 /aqp/v1/workflow、/aqp/v1/runs、/aqp/v1/workflow/issues，确认没有资产和历史结果。手填原题、导入文件、送审、切换 reviewer、审核、冻结，先运行单题再执行全量。第一份导出的 JSON 必须有 trace.source 为 ISOLATED，模型题有 review.model、判据及 billing。未核验的历史批次仍能浏览和分析。

## 2　代码位置与调用约定

下表中 Agent 相对路径从 [主工程 Java 目录](../agent-learning/src/main/java/com/ai/agentlearning/) 起算，控制端从 [AQP Java 目录](src/main/java/com/ai/aqp/) 起算。

| 层次 | 类、文件 | 实际职责 |
|---|---|---|
| Agent 轨迹 | observability/TurnTrace.Node.toolSummary | 读取本次轮次节点。只输出受限标识、逻辑检索来源和状态，最多 32 条。RAG_SEARCH 区分前置检索和补查，保留 TIMEOUT、EMPTY 等真实结论。底层连接被取消不能替代业务检索结论。 |
| Agent 通道 | evaluation/ReviewChannel、evaluation/ExecutionReceipt、service/impl/ConversationServiceImpl | 普通在线问答不返回离线签名。仅明确授权的离线请求在提交答案后携带回执，采样在线事件保留脱敏工具状态，追加反馈沿用原状态。 |
| 回执验证 | client/AskSseClient、dto/AgentTrace | 核对 SSE 终态及会话消息，再核验原请求编号、环境、制品、轮次、尝试、问题、回答、知识证据及工具摘要。用量诊断按会话、轮次和尝试匹配。 |
| 判分 | grader/ModelJudge、runner/RunWorker、runner/QualityWorker、dto/OnlineSample、dto/Review、service/RunPlanner | 判据、工具状态和知识片段分开传给裁判。硬文本约束失败不能由模型抵消。原答重判读取留存证据，不能重新向 Agent 提问。 |
| 导入 | service/impl/ImportService | 预检和提交使用同一解析、格式、源内容、目标代次和行摘要。JSON 整份严格解析。显式 JSONL 才允许逐行纠错，完整包装不能作为其中一行。AUTO 兼容旧版完整对象和每行一个有效对象。 |
| 问题与保护 | service/impl/IssueService、repository/ProjectRepository、dto/Workflow、controller/WorkflowController、security/LocalAccessFilter | 记录原判据与当前判据、最新失败父试次、审核角色及实际构建，区分同构建复现、修复复验、判据纠错和全量回归。 |
| 报告 | service/impl/ReportService、ReportReviewService | 报告展示与提交使用同一判定。复核时在项目锁内重读状态、摘要、有效标准、候选和未决问题。 |
| 界面 | [studio.js](src/main/resources/static/studio.js)、[studio.css](src/main/resources/static/studio.css)、[quality.js](src/main/resources/static/quality.js) | 展示导入格式、原题与新标准、父试次、纠错审核、阻断链接、分母、判分用量、不可比原因。在线转正后的首跑单独标作转正试跑。 |

### 回执信任边界

Agent 在启动时通过 ApplicationHome 定位 JAR 并流式计算摘要。v1 协议按 UTF-8 字节长度分别编码协议版本、环境、构建、试次、会话、轮次、尝试、问题、回答、知识证据、工具状态，使用 JCA HmacSHA256。客户端使用独立配置验签并对比预期摘要。开发目录、短构建标识、无密钥、内容不一致按 UNVERIFIED 处理，回放和显式模拟另列。部署授权始终为 false。

这是同一管理域的双端认证。控制端也持有共享密钥，无法据此证明第三方不可抵赖性、外部供应商账单或业务数据库写入成功。制品标识仅覆盖 JAR，不证明远端知识库快照和其他运行配置相同。变更账号、知识版本或实验配置要另行冻结并留痕，不能只换文字修复编号。

## 3　问题单状态与并发

[迁移 V8](src/main/resources/db/migration/V8__verification_scope.sql) 增加 aqp_issue.original_items、aqp_issue_run.actor 和 source_trial。原题及关联项在建单时固化，替代只推进当前必测版本。历史单题仅在能恢复原引用时回填，多关联旧单缺原始依据需重新建立可追溯关系。旧步骤缺操作者或回执不能自动升级为已核验。

| 用户动作 | 路由后缀 | 约束和结果 |
|---|---|---|
| 原构建复现 | runs/plan、runs | 使用原试次 sourceTrials 复测或整批重跑。记录新失败，成功不会撤销原单复验义务。 |
| 产品修复 | workflow/issues/{id}/verify | 当前必测项必须与原来一致并已审。缺可核验基线、当前构建等于基线或曾在本单失败均拒绝。新批次还要逐试次核验签名与构建。 |
| 判据纠错 | workflow/issues/{id}/correct | 先退回或失效、建高修订、审核通过、批准替代，再由 reviewer 核对前后判据并填写理由。expectedItems 必须逐项等于当前引用。通过后为“判据纠错待入集”，步骤 RULE 独立留痕。 |
| 沉淀与全量 | workflow/issues/{id}/regress | 合并历史保护和必测项，不可缩小。复用复验依据、目标和构建。自身通过而其他保护项失败时单列“其他保护项阻断”，自身复发仍为“待继续修复”。 |
| 独立复核 | workflow/report-reviews | 仅当前完整有效回归可送审。项目内未完成的义务阻断正向复核，不能靠额外跑一份绿报消除。HOLD 或 OBSERVE 仅为离线意见。 |

写操作沿用 Idempotency-Key。推进同时核对 expectedSeq，跨实例重投返回同一批次。立项、冻结、回归、替代、确认失败和复核争用同一项目锁，远程推理在事务外。对同一用例修订的已有问题优先关联，按 issue_id 与 trial_id 去重。每个必测项优先继承本题最近失败，缺失时按上一批同题或首条来源回退。变更不在保护清单中的判据保留原候选，但未解问题依然独立阻断。

## 4　指标、比较与复核

- 两批存在共同根试次时按根配对。独立批次按 caseId、revision、ordinal 配对，输入、目标端口、判分器及可判性均需相符。独立随机重复不推断配对。四道题中换一道修订时会出现五行，其中三行可比，旧、新修订各占一个未配对槽。
- M14 按实际有权重要点的语义样本计算并展示覆盖。M19 使用受理至结果落库耗时，另列单试次处理 P95。M20 只汇总可核对的 Agent 执行，裁判首判与重判另列。裁判按模型及供应商请求 ID 去重，缓存和推理属于子项。缺报或重复导致该组总量不可判，不能填零。M21 仍需账本和价目。
- [复算工具](scripts/recompute_aqp.py) 只读真实导出，运行 `python3 -B scripts/recompute_aqp.py 报告.json`。校验计划、分布、覆盖、时钟、逐试次证据、指标与裁判分账。复算一致证明计算可重现，无法代替回答正确性审核。
- 业务原文、轨迹和会话编号均需按敏感数据管理。验收附件限本机使用，绝不提交运行密钥、完整进程环境或服务日志。

