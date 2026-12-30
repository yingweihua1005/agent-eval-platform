# Agent 评测平台第一阶段技术实现与源码导读

> 当前工作台的八组菜单、报告查询、后台归档、异常恢复和实际验收见[第五阶段手册](docs/workbench-phase5.md)。旧文中的金标审核对应标准答案审核，冻结版本对应保存固定版本。

> 当前启动方式与跨仓接口见[独立工程手册](docs/standalone.md)。历史模拟脚本仅作归档，不用于真实验收。

> 最新迁移、保护清单、原单复发与验收见 [第一阶段整改说明](PHASE1-REMEDIATION.md)。V2.2 新增业务见 [核心闭环实现说明](PHASE1.md)。下文记录原快速测试链路和分层迁移，旧版测试数量、行号与能力边界仅供历史对照。

本文对应 `feature/agent-evaluation` 上的本机开发版。读者可以从任一工作台按钮追到 HTTP 接口、Java 方法及 MySQL 记录。环境配置、启动命令和临时体验入口见 [运行手册](README.md)。

**先看三个位置**　[页面提交](src/main/resources/static/workbench.js#L158) → [计划和批次落库](src/main/java/com/ai/aqp/service/impl/RunServiceImpl.java#L49) → [后台执行](src/main/java/com/ai/aqp/runner/RunWorker.java#L33)。提交请求只返回批次号。若想在调试器里看到 Agent 回答，请在后台任务线程和被测 Agent 进程分别下断点。

## 1. 代码在何处，怎样在 IDEA 打开

在 IDEA 中分别打开 agent-eval-platform 和 agent-learning 的 POM，均选 JDK 21。评测入口 [AqpApplication](src/main/java/com/ai/aqp/AqpApplication.java) 可单独打包。下文指向被测端的源码链接仅用于平级检出后的代码导读。

### 原应用已有的接入点

| 文件 | 接入方式 | 职责 |
|---|---|---|
| [EvaluationEntryController.java](../agent-learning/src/main/java/com/ai/agentlearning/controller/EvaluationEntryController.java#L11) | 已有入口 | `GET /api/evaluation/access`。仅向本机 IPv4 回环请求返回合法的 `AQP_PORT`，其他情况返回 0 |
| [evaluation-entry.js](../agent-learning/src/main/resources/static/evaluation-entry.js) | 已有入口 | 本机页面读取端口，插入新标签页链接。没有配置时保持原页面，入口可见不表示服务已就绪 |
| [聊天页](../agent-learning/src/main/resources/static/index.html#L229) 和 [监控页](../agent-learning/src/main/resources/static/monitor.html#L9) | 加载脚本 | 加载上述入口脚本 |
| [仓库 README](../agent-learning/README.md) | 文档索引 | 增加工作台入口和文档索引 |

原有 Java 业务类、主工程 Maven 依赖和业务表结构都保持原样。工作台从另一个进程访问问答服务，运行时仍会经原有业务流程产生会话、轮次和已启用的诊断记录，需使用专用测试环境。

### 与主工程统一的技术基线

| 面向 | 统一做法 | 实现与边界 |
|---|---|---|
| 构建 | Maven、Java 21、Spring Boot 3.5.16、Boot Maven Plugin | [主工程 POM](../agent-learning/pom.xml) 和 [评测 POM](pom.xml) 各自产生可执行 JAR，无父子模块依赖 |
| Web | Spring MVC、Jakarta Validation、Jackson、Lombok | 控制器接收 record DTO，构造注入，约束在 HTTP 边界校验。工作台保留原生 HTML/CSS/JS 和 `resources/static`，无新增前端构建步骤，未引入主聊天页使用的 jQuery |
| 持久化 | MyBatis-Plus Boot 3 Starter 与 JSqlParser 3.5.18、MySQL Connector/J、Flyway | [MybatisPlusConfig](src/main/java/com/ai/aqp/config/MybatisPlusConfig.java) 注册独立 Mapper 扫描与 MySQL 分页插件。普通单表操作复用 [BaseRepository](src/main/java/com/ai/aqp/repository/BaseRepository.java)，复合主键、行锁、批量写入和跨表查询显式处理 |
| 配置 | [application.yml](src/main/resources/application.yml)、[@ConfigurationProperties](src/main/java/com/ai/aqp/config/AqpProperties.java)、[PropertiesConfiguration](src/main/java/com/ai/aqp/config/PropertiesConfiguration.java) | 保留 AQP 系列变量、回环绑定、严格 JSON 字段、禁止 Flyway 清库及 SQL 自动初始化。端口越界、构建为空、口令不合规、靶场凭据不成对会阻止启动 |
| 可观测与测试 | Actuator、Micrometer、Spring Boot Test、JUnit 5、Mockito | 本机身份保护健康与指标。独立单测不依赖运行中的 Agent，双实例验收另起真实问答应用 |

AgentScope、Redis、模型、知识检索和 MCP 的配置归原应用。评测服务通过问答和会话 HTTP 接口使用这些能力，未复制原应用的 Agent 实现，也无需连接原业务库。是否触发某条工具链取决于原 Agent 的路由、输入和测试环境。

### 重构前后如何找代码

以下路径相对 `src/main/java/com/ai/aqp/`。根包只保留启动类。每个链接可直接查看具体实现。

| 原位置 | 当前入口 | 职责 |
|---|---|---|
| AqpApplication | [AqpApplication](src/main/java/com/ai/aqp/AqpApplication.java) | 启动独立应用，启用定时任务 |
| LocalAccess | [security/LocalAccessFilter](src/main/java/com/ai/aqp/security/LocalAccessFilter.java) | 校验来源、Host、HTTP Basic 与写请求头。浏览器只使用 evaluator，访问原监控页时仍需靶场账号 |
| EvalController 的题库、题集 | [AssetController](src/main/java/com/ai/aqp/controller/AssetController.java) → [AssetService](src/main/java/com/ai/aqp/service/AssetService.java) → [AssetServiceImpl](src/main/java/com/ai/aqp/service/impl/AssetServiceImpl.java) | 读取最新修订、保存、冻结、处理重复提交 |
| EvalController 的批次 | [RunController](src/main/java/com/ai/aqp/controller/RunController.java) → [RunService](src/main/java/com/ai/aqp/service/RunService.java) → [RunServiceImpl](src/main/java/com/ai/aqp/service/impl/RunServiceImpl.java) | 预检、提交、查询、取消、证据 |
| EvalController 的约束 | [CaseValidator](src/main/java/com/ai/aqp/service/CaseValidator.java)、[RunPlanner](src/main/java/com/ai/aqp/service/RunPlanner.java) | 检查内容与修订、批量上限、题集、父批次与复测来源 |
| EvalController 的异常响应 | [EvaluationException](src/main/java/com/ai/aqp/exception/EvaluationException.java) → [ApiExceptionHandler](src/main/java/com/ai/aqp/controller/ApiExceptionHandler.java) | 404、409、422 统一返回 `message` 字段 |
| Evaluation 中的记录 | [dto](src/main/java/com/ai/aqp/dto) | [CaseItem](src/main/java/com/ai/aqp/dto/CaseItem.java)、[RunRequest](src/main/java/com/ai/aqp/dto/RunRequest.java)、[RunPlan](src/main/java/com/ai/aqp/dto/RunPlan.java)、[RunDetail](src/main/java/com/ai/aqp/dto/RunDetail.java)、[TrialResult](src/main/java/com/ai/aqp/dto/TrialResult.java) 等保留原 JSON 字段 |
| Evaluation 中的编码、判分 | [PlanCodec](src/main/java/com/ai/aqp/codec/PlanCodec.java)、[AnswerTextGrader](src/main/java/com/ai/aqp/grader/AnswerTextGrader.java) | 隔离持久化 JSON 和 MVC 配置，保持摘要稳定。文本判分独立于传输协议 |
| RunWorker 的事务 | [ExecutionService](src/main/java/com/ai/aqp/service/ExecutionService.java) → [ExecutionServiceImpl](src/main/java/com/ai/aqp/service/impl/ExecutionServiceImpl.java) | 由 [ExecutionJournal](src/main/java/com/ai/aqp/runner/ExecutionJournal.java) 分段提交领取、调用登记、原答、评分和发布 |
| RunWorker 的调度 | [runner/RunWorker](src/main/java/com/ai/aqp/runner/RunWorker.java) → [EvaluationMetrics](src/main/java/com/ai/aqp/observability/EvaluationMetrics.java) | 领取后外呼、核实、判分，写回成功才计数 |
| AskSseClient | [client/AskSseClient](src/main/java/com/ai/aqp/client/AskSseClient.java) → [AgentReply](src/main/java/com/ai/aqp/client/AgentReply.java) | 接收试次号、问题及剩余秒数，校验 SSE，核实持久化会话，返回协议错误或带核验状态的回答 |

### 从表定位持久层

| 表 | 仓储 | Mapper 与实体 | 关键行为 |
|---|---|---|---|
| aqp_case_revision | [CaseRevisionRepository](src/main/java/com/ai/aqp/repository/CaseRevisionRepository.java) | [CaseRevisionMapper](src/main/java/com/ai/aqp/mapper/CaseRevisionMapper.java) / [CaseRevision](src/main/java/com/ai/aqp/entity/CaseRevision.java) | 复合主键用显式 SQL，避免仅按 case_id 操作所有修订 |
| aqp_suite_snapshot | [SuiteSnapshotRepository](src/main/java/com/ai/aqp/repository/SuiteSnapshotRepository.java) | [SuiteSnapshotMapper](src/main/java/com/ai/aqp/mapper/SuiteSnapshotMapper.java) / [SuiteSnapshotEntity](src/main/java/com/ai/aqp/entity/SuiteSnapshotEntity.java) | 整组有序输入一次写入，按时间和编号取最近 50 组 |
| aqp_run | [RunRepository](src/main/java/com/ai/aqp/repository/RunRepository.java) | [EvaluationRunMapper](src/main/java/com/ai/aqp/mapper/EvaluationRunMapper.java) / [EvaluationRun](src/main/java/com/ai/aqp/entity/EvaluationRun.java) | Mapper 插入和查重，JDBC 处理历史投影、时间戳、竞争领取和终态收敛 |
| aqp_trial | [TrialRepository](src/main/java/com/ai/aqp/repository/TrialRepository.java) | [EvaluationTrialMapper](src/main/java/com/ai/aqp/mapper/EvaluationTrialMapper.java) / [EvaluationTrial](src/main/java/com/ai/aqp/entity/EvaluationTrial.java) | Mapper 按序读证据、锁定待执行项、查失联候选，JDBC 批量入队与条件更新 |

两种访问方式共享 Spring 管理的控制库数据源和事务。MyBatis 一级缓存范围设为 `STATEMENT`，避免 JDBC 修改后同一会话再次读到旧状态。数据库时间转 Unix 毫秒后，列表返回数值，详情输出 UTC ISO 字符串。

## 2. 从“运行单题”走一遍实现

```mermaid
sequenceDiagram
    actor U as 使用者
    participant W as workbench.js
    participant C as RunController
    participant S as RunServiceImpl
    participant D as aqp_control
    participant R as RunWorker
    participant T as ExecutionServiceImpl
    participant H as AskSseClient
    participant A as 原 Agent 应用
    U->>W: 输入问题和可选文本规则，点击运行单题
    W->>C: POST /aqp/v1/runs/plan
    C->>S: preview
    S-->>W: 返回计划摘要和总数
    W->>C: POST /aqp/v1/runs + Idempotency-Key
    C->>S: submit
    S->>D: 重验计划，同一事务插入批次和明细
    S-->>W: 返回 runId
    R->>T: claim
    T->>D: 锁定批次和首条排队项，标记 RUNNING
    T-->>R: 事务提交后返回 Task
    R->>H: ask(trialId, question)
    H->>A: POST /api/ask
    A-->>H: start、可选 delta、done 或 error
    opt 完整且有非空回答
        H->>A: GET /api/sessions/{sessionId}?limit=1
        A-->>H: 持久化的用户问题和助手回答
    end
    H-->>R: AgentReply
    R->>R: 核实后判分，证据不足记 UNKNOWN，协议错误记 ERROR
    R->>T: finish
    T->>D: 条件更新结果，按剩余任务决定批次终态
    loop 运行期间
        W->>C: GET /aqp/v1/runs/{runId}
        C-->>W: RunDetail
    end
    W-->>U: 展示回答、逐条判定、进度和诊断链接
```

### 调试断点与应该看到的值

用 [临时联调环境](README.md#直接体验) 的「你好」举例，必含词填「测试回答」，禁用词填「已撤销」。本机模型桩对此题返回「测试回答」。换成真实模型，实际内容和判定都可能不同。

| 顺序 | 建议断点 | 检查对象 |
|---|---|---|
| 1 | [editor.onsubmit](src/main/resources/static/workbench.js#L344) → [run](src/main/resources/static/workbench.js#L158) | 临时题为 `caseId=null, revision=0`。保存过的题内容变更后直接跑也按临时题处理 |
| 2 | [preview](src/main/java/com/ai/aqp/service/RunPlanner.java#L41) | 检查修订、题集和来源。单题运行一次时 `total=1`。预检请求不调用模型 |
| 3 | [submit](src/main/java/com/ai/aqp/service/impl/RunServiceImpl.java#L49) | 重做预检并校验摘要，同一事务写入 1 条 run 和 1 条 trial。此时拿到 runId，还没有回答 |
| 4 | [claim](src/main/java/com/ai/aqp/service/impl/ExecutionServiceImpl.java#L25) → [send](src/main/java/com/ai/aqp/client/AskSseClient.java#L71) | 断点从 HTTP 线程切到调度线程。`requestId=trialId`，不传 sessionId，必含词及禁用词不会传给模型 |
| 5 | 原应用 [QuestionController.ask](../agent-learning/src/main/java/com/ai/agentlearning/controller/QuestionController.java#L47) → [ConversationServiceImpl.askStream](../agent-learning/src/main/java/com/ai/agentlearning/service/impl/ConversationServiceImpl.java#L162) → [commitAnswer 调用处](../agent-learning/src/main/java/com/ai/agentlearning/service/impl/ConversationServiceImpl.java#L276) | 观察原系统分配的会话、轮次和执行尝试，模型生成及最终提交沿用原流程 |
| 6 | [decodeStream](src/main/java/com/ai/aqp/client/AskSseClient.java#L137) | 从 start 取 AgentTrace，只采信 done.answer。当前实现收完整个 SSE 响应再解析，页面展示逐项进度，不做逐字流式显示 |
| 7 | [reconcile](src/main/java/com/ai/aqp/client/AskSseClient.java#L95) → 原应用 [history](../agent-learning/src/main/java/com/ai/agentlearning/controller/QuestionController.java#L82) → [getHistory](../agent-learning/src/main/java/com/ai/agentlearning/service/impl/ConversationServiceImpl.java#L528) | 校验 sessionId、turnId、attemptNo、user / assistant 顺序和原文。读回缺失或不匹配时保留回答，跳过判分并返回 UNKNOWN |
| 8 | [grade](src/main/java/com/ai/aqp/grader/AnswerTextGrader.java#L19) → [finish](src/main/java/com/ai/aqp/service/impl/ExecutionServiceImpl.java#L35) → [detail](src/main/java/com/ai/aqp/service/impl/RunServiceImpl.java#L73) → [renderReport](src/main/resources/static/workbench.js#L210) | 确认 `trial.status=DONE` 与 `result.verdict=PASS`。改成必含「不会出现」再跑得到 FAIL。清空两组词再跑得到 UNKNOWN |

调试时注意时限。HTTP 执行任务最多等待 95 秒，后台按数据库时钟检查到期的执行尝试，默认 150 秒。长时间挂起某一进程可能触发超时。

## 3. 页面按钮、接口与数据的对应关系

工作台页面在 [index.html](src/main/resources/static/index.html)，交互在 [workbench.js](src/main/resources/static/workbench.js)，样式在 [workbench.css](src/main/resources/static/workbench.css)。下面接口均以 `/aqp/v1` 开头。WorkBuddy 的离线 HTML 是设计参考，实际运行服务读取本工程的 static 目录。

| 使用者操作 | 前端位置 | HTTP 与后端处理 |
|---|---|---|
| 打开页面 | [初始化](src/main/resources/static/workbench.js#L406) | GET /target、/cases、/suites → target、cases、suites |
| 保存题目或新修订 | [save](src/main/resources/static/workbench.js#L99) | POST /cases → [save](src/main/java/com/ai/aqp/service/impl/AssetServiceImpl.java#L35)，追加修订 |
| 保存为固定题集 | [suiteForm.onsubmit](src/main/resources/static/workbench.js#L144) | POST /suites → [freeze](src/main/java/com/ai/aqp/service/impl/AssetServiceImpl.java#L61)，复制当时的题目、修订和规则。只接受已保存且有规则的题 |
| 单题、选题、全部、日常回归 | [运行入口](src/main/resources/static/workbench.js#L158) | 统一走 POST /runs/plan 和 POST /runs。日常回归携带 snapshotId，服务端核对整个题目列表 |
| 查看历史与进度 | [route](src/main/resources/static/workbench.js#L256) | GET /runs 取最近 50 批。GET /runs/{id} 取详情，活动批次约每 800 毫秒轮询一次 |
| 执行详情 | [showEvidence](src/main/resources/static/workbench.js#L328) | GET /trials/{id}/evidence → [evidence](src/main/java/com/ai/aqp/service/impl/RunServiceImpl.java#L83)，读取这一项的问答、规则结果和 Trace 引用 |
| 查看单轮诊断 | [renderResult](src/main/resources/static/workbench.js#L180) | 构建和端口匹配且有 Trace 时，跳到原 [monitor.js 的 selectTurn](../agent-learning/src/main/resources/static/monitor.js#L426)，按 turnId 和 attemptNo 找到原 [DiagnosticController](../agent-learning/src/main/java/com/ai/agentlearning/controller/DiagnosticController.java#L43) 中的执行记录 |
| 取消 | [取消按钮](src/main/resources/static/workbench.js#L384) | POST /runs/{id}:cancel → [cancel](src/main/java/com/ai/aqp/service/impl/RunServiceImpl.java#L89)，仅取消排队项，已发出的请求继续收尾 |
| 整批重跑、复测失败与错误 | [again 和 retry](src/main/resources/static/workbench.js#L392) | 再走预检和提交。整批重跑复制原题和重复次数，失败复测带 parentId、sourceTrials。服务端校验原批已结束、执行归属、原修订和 FAIL / ERROR 范围 |

### 请求样例与失败定位

在已登录的工作台里，可以从浏览器网络面板核对以下请求。单题临时测试先向 `POST /aqp/v1/runs/plan` 发送以下 JSON。非 GET 请求须带 `X-AQP: 1` 和 `Content-Type: application/json`。

```json
{
  "items": [
    {
      "caseId": null,
      "revision": 0,
      "spec": {"question": "你好", "must": ["测试回答"], "forbid": ["已撤销"]}
    }
  ],
  "repeats": 1,
  "parentId": null,
  "sourceTrials": [],
  "snapshotId": null
}
```

1. 预检返回 `plan`、`planDigest` 和 `total`。浏览器核对目标，超过 10 次会额外确认。预检只读，不向 Agent 发问。
2. 将上面的完整对象作为 `request`，把预检返回的摘要作为同级 `planDigest`，携带 UUID 请求头 `Idempotency-Key` 提交到 `POST /aqp/v1/runs`。响应的 `runId` 用于查进度。预检与提交之间替换问题、规则、端口或构建都会使摘要不一致。
3. 后台向 `POST /api/ask` 只发送 `{"question":"你好","requestId":"本条 trialId"}`，另带 `X-Agent-Request: 1`。没有 sessionId，每次重复使用新会话。期望词不会进入 Agent 的请求。
4. 客户端设置 4 秒连接超时、默认 90 秒问答请求超时、5 秒会话核验请求超时，任务等待上限 95 秒。分别限制事件流和会话响应为 2 MiB。空白回答、重复终态、乱序或截断流不会成为通过证据。
5. `GET /aqp/v1/runs/{id}` 返回 `run` 和 `trials`。单项 `result` 含 verdict、reason、answer、trace、checks。命中位置 offset 是 Java 字符串的 UTF-16 下标，未命中为 -1。执行错误查看 reason，具备 trace 时再定位原平台诊断。

| 返回或现象 | 排查位置 | 处理 |
|---|---|---|
| 400 | DTO 约束、未知字段、请求头 UUID | 问题最多 8000 字符，每类规则最多 24 条、每条 200 字符。首次运行也须传空数组 sourceTrials |
| 401 / 403 | LocalAccessFilter | 检查本机地址、工作台账号、写请求头，靶场身份单独配置 |
| 404 | 修订、快照、批次、执行不存在 | 核对完整编号、服务端口与控制库 |
| 409 | 修订、快照、幂等键或计划不匹配 | 刷新题库或重新预检。响应丢失先查历史，避免直接产生新批次 |
| 422 | 题目规则冲突、重复、数量或父批次约束 | 修订后重新预检。已保存题初跑最多 500 题，重复 1 到 5 次，每段不超过 50 题和 100 试次 |
| 长时间 QUEUED | RunRepository.lockNext | 核对 plan 中 build、agentPort、grader 与正在运行的实例，以及同批是否仍有 RUNNING |
| UNKNOWN / ERROR | 会话读回、SSE、超时、账号或下游 | 先核对 Agent 是否实际执行过。调用状态不确定时不会自动重发 |

## 4. 数据库与复测语义

控制库为 `aqp_control`。[V1](src/main/resources/db/migration/V1__local_evaluation.sql) 创建前三张业务表，[V2](src/main/resources/db/migration/V2__suite_snapshots.sql) 增加固定题集。原业务库的 Flyway 版本独立。

| 表 | 唯一定位 | 记录内容 |
|---|---|---|
| `aqp_case_revision` | case_id + revision | 每次保存一份 spec。相同基准修订并发保存时，后提交者会遇到修订冲突 |
| `aqp_run` | run_id | 批次、冻结的 plan JSON、plan_digest、提交意图 intent_key、父批次 parent_id 和状态 |
| `aqp_trial` | trial_id，批次内 position_no 唯一 | 每次执行的用例副本、开始时间、耗时、状态和 result JSON。trial_id 同时作为问答请求的 requestId |
| `aqp_suite_snapshot` | snapshot_id | 题集名称和当时的完整用例列表。后续新修订不会改写已有快照 |

### 两题批测示例

选择 A、B 两题，各跑 2 次。服务写入 1 条批次、4 条执行，按 A1、A2、B1、B2 排列。假设结果依次为 PASS、FAIL、ERROR、UNKNOWN，则已返回 4/4、已判定 2 项、文本通过率 1/2。此时还有一项错误和一项待核实。这个 50% 只描述已判定部分，不能推断业务成功率。

点「复测失败与错误」只提交 A2、B1 两条原执行的 ID 和输入副本，创建一条新批次和两条新执行。子批 `parent_id` 指向原批，`plan.request.sourceTrials` 按顺序保留 A2、B1 的 trial_id。原批四条记录和统计保持不变。点「整批重跑」则复用原输入和重复次数，另建四条执行。

**计划、提交、批次分开识别。** [digest](src/main/java/com/ai/aqp/codec/PlanCodec.java#L38) 基于计划序列化内容生成摘要。摘要校验输入，`Idempotency-Key` 区分用户提交意图，`runId` 标识已创建批次。同一键、同一摘要请求会返回原批次，同一键换计划返回 409。主动再跑需要新键。前端待提交的键保存在页面内存中，提交超时后若已刷新，先查历史，不能假设再次点击仍沿用原键。

### 只读排查

以下查询只在评测控制库执行。第二条中的问号用完整 runId 作为绑定值，工作台地址 `#run/<runId>` 或「执行详情」可取得完整值。不要用表格展示的八位缩写匹配。

```sql
SELECT run_id, parent_id, status, created_at,
       plan->>'$.build' AS target_build,
       plan->>'$.request.repeats' AS repeats,
       plan->>'$.request.snapshotId' AS snapshot_id
FROM aqp_run
ORDER BY created_at DESC
LIMIT 10;

SELECT position_no, trial_id, status, duration_ms,
       spec->>'$.caseId' AS case_id,
       spec->>'$.revision' AS revision,
       result->>'$.verdict' AS verdict,
       result->>'$.reason' AS reason,
       result->>'$.trace.turnId' AS turn_id,
       result->>'$.trace.attemptNo' AS attempt_no
FROM aqp_trial
WHERE run_id = ?
ORDER BY position_no;
```

从结果行取 turn_id / attempt_no，到原应用的 `/monitor.html?turn=<turn_id>&attempt=<attempt_no>` 核对。有些执行在 start 前就失败，缺少轮次标识。诊断还可能未写入、已过期或账号不可见，不应使用其他轮次补位。

## 5. 执行状态、判定与一致性

- **执行调度**　[RunWorker.next](src/main/java/com/ai/aqp/runner/RunWorker.java#L29) 默认每 300 毫秒按本实例空闲名额领取。按构建、端口和规则版本选择批次，使用 MySQL 的 `FOR UPDATE SKIP LOCKED` 领取。一个批次同一时刻最多有一项在途。控制服务本身不用 Redis 队列，测试环境中的 Redis 供被测 Agent 使用。
- **正常结束**　批次经历 QUEUED → RUNNING → DONE。单项 DONE 表示已收尾，即使判定为 FAIL、UNKNOWN 或 ERROR 也会显示 DONE。批次取消时未派发项变成 CANCELLED，有在途任务则先进入 CANCELLING，收尾后才进入 CANCELLED。
- **执行恢复**　[执行记录与恢复原则](docs/execution-v15.md)。执行器优先接管超时任务，旧领取凭证失效。未取得问答或裁判回执时停止派发，等待核账。
- **判定依据**　规则版本为 `answer-text-v1`。逐条检查区分大小写的子串，全部必含存在且全部禁用词缺席才通过。没有规则或无法核实会话归属时为 UNKNOWN，回答为空、协议错误或执行失败等为 ERROR。SSE 有效性检查和文本规则无法替代工单、订单等业务终态核验。
- **比较范围**　[comparison](src/main/resources/static/workbench.js#L197) 在浏览器中匹配子批与父批的用例列表、重复次数、判定器版本和端口，再按位置统计新增失败、转为通过及无法判定。构建标签由操作者填写，未验签，也未校准环境或计算统计显著性。结果仅供排查。

### 事务边界与双实例竞争

| 操作 | 事务与并发行为 | 出错后的结果 |
|---|---|---|
| 保存用例、题集 | 单次追加写，已有输入不可变。唯一键冲突时检查意图和正文 | 同键同内容复用，其他冲突返回 409 |
| 提交批次 | `RunServiceImpl.submit` 使用 READ_COMMITTED。Mapper 写批次，JdbcTemplate 批量写执行项 | 明细写入失败整体回滚。另一个实例抢先提交时，只允许同键同摘要复用原编号 |
| 预检、详情 | 对外读接口使用只读 REPEATABLE_READ。提交复核使用提交事务，只允许引用 DONE 的父批次 | 详情的批次头和执行列表来自同一个快照 |
| 领取 | `ExecutionServiceImpl.claim` 先锁批次再锁最小排队序号，提交后返回任务 | 其他实例跳过已锁批次。HTTP 在事务外运行 |
| 取消 | `RunServiceImpl.cancel` 先把可运行批次变更为 CANCELLING，取消 QUEUED 及尚在预检的 CLAIMED | 无在途时立即变成 CANCELLED，有在途时由最后一次写回结束 |
| 完成或失联 | 先保存评分检查点，再按领取凭证发布，只允许 RUNNING 试次收尾 | 已保存评分只重做发布。已派发无回执时进入 VERIFY，原答和旧结论保留 |

同一控制库的多个实例须使用一致的靶场与凭据。构建标签由操作者填写，不能证明二进制内容。数据库行锁控制领取与结果归属，无法对下游副作用提供跨进程的“恰好一次”保证。

### 运行指标

服务采用与主工程一致的 `health,metrics` 暴露清单。使用工作台 Basic 身份访问本机同端口。`/actuator/health` 仅显示健康状态，`/actuator/metrics` 可列举指标。`/actuator/env` 没有开放。以下两个自定义指标要在相应事件发生后才会出现。

| 路径 | 说明 |
|---|---|
| `/actuator/metrics/aqp.trials.completed` | 当前进程成功写回的次数，按 verdict 分组。未派发即取消的记录不计数 |
| `/actuator/metrics/aqp.trials.duration` | 当前进程发布的首判从领取至收尾的数据库耗时，含失联等待，不代表模型响应时长 |

指标不携带题目、答案、账号、业务主键或口令。实例重启会重置内存指标，多个实例需分别采集。历史报告以控制库为准。

## 6. 开发与变更规范

1. **保持独立构建**。新增评测代码放在 `com.ai.aqp` 下。主工程和评测工程的共同依赖按同一版本基线维护。跨应用调用走 HTTP 契约，避免直接导入主工程业务类或查询其表。
2. **按职责放置代码**。Controller 只做绑定、校验和委派，业务接口放 `service`，实现与事务放 `service/impl`，持久化细节放 `repository` 和 `mapper`。调度器只协调任务、客户端、判分器与指标。外部调用放在数据库事务外。事务方法经 Spring Bean 跨对象调用。
3. **类型与注入**。对外数据使用具名 record，表实体放 `entity`，主键由业务产生时标为 INPUT。复合主键写专用 Mapper。依赖优先使用 final 字段和 Lombok 构造注入。敏感配置不打印，不将外部异常正文作为业务提示。
4. **兼容已有数据**。修改 DTO 字段顺序、空值策略或规则语义前，检查旧计划摘要、旧题集和历史报告。规则改变时更新判分版本并处理旧队列。数据库变化追加 Flyway 版本，不回改已执行脚本。
5. **中文注释**。类注释交代职责，接口注释说明业务语义，关键分支解释锁顺序、失败归属、幂等条件、规则限制。新增功能同步更新调用路径、测试和运行手册。
6. **提交前验证**。按 [运行手册](README.md) 分别构建两个 JAR。运行集成脚本检查技术基线、身份认证、业务回归、事务、诊断、浏览器交互。变更持久化格式或依赖时再跑旧版升级验证。

## 7. 验证与升级

| 位置 | 验证内容 |
|---|---|
| [AqpPropertiesTest](src/test/java/com/ai/aqp/config/AqpPropertiesTest.java) | 匿名与认证配置、错误端口、空构建、弱口令和凭据配对、配置文本脱敏 |
| [PlanCodecTest](src/test/java/com/ai/aqp/codec/PlanCodecTest.java) | 固定旧版样本摘要，检查序列化往返、构建、端口、重复次数 |
| [RunPlannerTest](src/test/java/com/ai/aqp/service/RunPlannerTest.java) | 批量上限、矛盾规则、重复选题、重复来源 |
| [AskSseClientTest](src/test/java/com/ai/aqp/client/AskSseClientTest.java) | 心跳和分帧、非法与截断流、同一尝试的原文核验 |
| [AnswerTextGraderTest](src/test/java/com/ai/aqp/grader/AnswerTextGraderTest.java) | 文本命中位置、缺失规则、空白回答、通过与失败 |
| [RunWorkerTest](src/test/java/com/ai/aqp/runner/RunWorkerTest.java) | 未核验回答、失联不补发、晚到回包不重复计数 |
| [verify_aqp.py](scripts/legacy/verify_aqp.py#L27) | check_build_baseline 比对两个 POM 的公共依赖声明和版本属性。check 使用临时 MySQL 和双实例验证认证、修订、计划、并发提交、指标、取消与诊断 |
| [事务故障验收](scripts/legacy/verify_aqp.py#L188) | check_transactions 仅在临时库制造第二条明细唯一键冲突，断言两张表行数都不变。模拟超过 150 秒的在途记录，核对 ERROR 和 CANCELLED |
| [浏览器验收](scripts/legacy/verify_aqp.py#L226) | browser 操作单题、保存、选题批测、全部运行、刷新、诊断、复测、日常回归、整批重跑和历史，在 1440、1280、1024、390 像素宽度检查横向溢出 |
| [升级验收](scripts/legacy/verify_aqp.py#L68) | seed_legacy 由旧 JAR 写入，verify_upgrade 在新实例逐项对照旧修订、题集、预检、提交、报告、证据及整批重跑预检 |

### 复跑步骤

使用本机 JDK 21。在仓库根目录执行，依赖与 Maven 镜像配置见 [运行手册](README.md)。旧版验证需要预先保留可信的旧版评测 JAR，存放在新工程 target 目录以外。

```bash
mvn package
mvn -f pom.xml clean package
python3 -B scripts/legacy/verify_aqp.py
# 有旧版 JAR 时，将 LEGACY_AQP_JAR 指向其绝对路径
python3 -B scripts/legacy/verify_aqp.py --legacy-jar "$LEGACY_AQP_JAR"
```

第一阶段本机验收通过主工程 175 个测试、独立评测工程 14 个测试。空库和旧版写入后启动新版两种联调路径均通过。验收运行真实 Agent 应用与两个评测进程，使用临时 MySQL、Redis、[本机模型和知识服务桩](../agent-learning/scripts/verify_diagnostics.py)，结束后清理临时环境。截图位于 `target/workbench.png` 和 `mobile.png`，下次 clean 会清除。

### 已有本机环境切换

先停止新提交并等旧队列收尾，保存旧 JAR 和控制库备份。按原变量启动新版，核对目标、题集、运行历史和一条旧证据，再在隔离环境运行一条已知结果的用例。此次未改变 Flyway V1、V2，不需重新建库。若启动失败，先排查端口、身份和库连接。需退回时先停止新版并核实在途执行，再用原配置启动保留的旧 JAR。避免新旧实例同时消费同一队列。

**当前验收边界**　已交付的是本机单人、单轮问答、文本断言和批量回归。评测服务会保存明文测试输入和回答，使用隔离环境与脱敏数据。当前的证据接口返回逐项记录和诊断引用，尚未实现独立业务事件账本。固定回归测试集未经过金标双盲校准。模型裁判、多轮仿真、双构建隔离实验、检索调优、组织权限与发布门禁仍属于后续工作，不能据此认定整套 WorkBuddy 方案已落地。
