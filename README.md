# Agent 评测平台 · 本机开发版

工程名为 `agent-eval-platform`。为兼容已有部署，继续使用 `AQP_*` 环境变量、`aqp_control` 数据库和 `/aqp/v1` 接口前缀。

**独立部署**　[启动、接口协议、数据保护及真实验收](docs/standalone.md) · [本次迁移验收记录](docs/split-acceptance.md) · [环境模板](.env.example)

**V2.2 入口**　[第二阶段九项整改、选版复验与最终验收](PHASE2-REMEDIATION.md) · [第二阶段 · 目标与版本、双版本执行、配对分析](PHASE2.md) · 　[第一阶段最终整改 · 判据、21 项指标、执行证据与环境快照](PHASE1-FINAL.md) · 　[真实验收版技术实现、启动与证据边界](PHASE1-LIVE.md) · 　[最新整改、验收与报告复算](PHASE1-REMEDIATION.md) ·　[评测中心](http://127.0.0.1:8091/studio.html) · [核心闭环技术实现、操作与验收](PHASE1.md) · [最终基线](docs/evaluation-review/v2.2/08-implementation-baseline.html)

从「用例库」录入或导入，在「金标审核」由另一账号复核，再冻结版本并执行。失败行支持转问题、复验和合并回归。旧首页保留快速测试、运行记录、线上质检和检索实验，顶部的「评测中心」可进入新流程。

[技术实现与源码导读](IMPLEMENTATION.md) 包含旧类到新类的对照、目录职责、从按钮到 Agent 的调用时序、事务边界、断点、只读排查 SQL、开发规范和升级验收。

本工程使用自己的 Git 仓库和 Maven 构建，使用 Java 21、Spring Boot 3.5.16、MyBatis-Plus 3.5.18、MySQL、Flyway、Lombok 和 Actuator。主工程无需引入评测依赖。配置见 [application.yml](src/main/resources/application.yml)，原接口保留。Flyway V5、V6 增加评测资产、试次来源和复核记录。

先输入问题，填写可选的必含词、禁用词，点「运行单题」。右侧显示实际答复、逐条判定和诊断链接。勾选用例后可以直接批测，或保存为固定题集，之后点「日常回归」按保存时的版本运行。

这个独立 Spring Boot 工程面向单项目本机靶场。它会向配置的 Agent 发起真实问答，产生会话、诊断和可能的下游请求及费用。请使用专用测试账号、独立业务库和隔离的下游服务。测试数据会以明文保存在本机控制库，仅使用脱敏或合成输入。不要接入生产环境或向其他用户开放端口。

## 真实环境运行

使用 JDK 21、Maven 和独立的 MySQL、Redis。先阅读 [隔离部署与配置](PHASE1-LIVE.md)，分别准备 Agent 和控制库账号、知识库、模型凭据与回执密钥。真实执行会收费。

```bash
mvn -DskipTests package
```

旧的 verify_aqp.py 等开发脚本包含模拟依赖，不作为真实验收入口。仅构建成功也不代表业务验收通过。

## 连接已有的本机测试 Agent

1. 单独准备名为 aqp_control 的空 MySQL 库，使用仅有该库迁移和读写权限的专用账号。Flyway 会自动创建并升级评测专用表。不要和问答应用共用 schema。
2. 在隔离测试 Agent 的现有启动环境增加 `AQP_PORT=8091`，即可从聊天页和监控页跳转。不开启入口也可直接访问工作台。若需要单轮诊断，按[原平台说明](../agent-learning/README.md#监控面板与单轮诊断)启用诊断。
3. 在独立终端按下表设置评测服务变量，然后从仓库根目录运行 `java -jar target/agent-eval-platform-0.1.0-SNAPSHOT.jar`，打开 [Agent 评测平台](http://127.0.0.1:8091/)。编辑账号为 evaluator，审核账号为 reviewer。

| 环境变量 | 取值 |
|---|---|
| AQP_PASSWORD | 工作台独立口令，至少 16 位 ASCII 字符 |
| AQP_REVIEWER_PASSWORD | 审核专用独立口令，至少 16 位 ASCII 字符。留空时无法审批 |
| AQP_ISOLATED_ENV / AQP_RECEIPT_KEY | 两端相同的隔离环境名和独立随机回执密钥，详见真实验收文档 |
| AQP_CHANNEL_KEY | 与隔离 Agent 使用同一专用值，至少 32 字符，供区分评测流量 |
| AQP_JUDGE_URL / AQP_JUDGE_MODEL / AQP_JUDGE_KEY | 语义金标使用的完整裁判接口、模型和凭据，仅配置受信任服务 |
| AQP_DB_USER / AQP_DB_PASSWORD / AQP_DB_PORT | 本机控制库账号默认 aqp，密码必填，端口默认 3306 |
| AQP_PORT | 工作台端口，默认 8091 |
| AQP_AGENT_PORT | 必填，专用 Agent 的回环 HTTP 端口，不能填写工作台端口 |
| AQP_AGENT_USER / AQP_AGENT_PASSWORD | 被测服务的测试账号、密码。启用账号校验时必须成对配置，查看诊断时浏览器也需登录该账号 |
| AQP_BUILD | 正式离线评测使用 Agent JAR 的完整 SHA-256 小写值。旧短标识只能用于探索 |

同一控制库的实例必须属于同一信任域，共用相同靶场、账号与构建设置。切换构建或端口前先结束旧队列。关闭本机服务并移除 Agent 的 AQP_PORT 可停用入口，现有控制库数据保留。

使用工作台账号访问同端口的 `/actuator/health` 和 `/actuator/metrics`。完成执行后可查看 `aqp.trials.completed` 和 `aqp.trials.duration`，口径见 [运行指标](IMPLEMENTATION.md#运行指标)。

## 运行语义

- 题库保存以修订追加。更改已载入问题后直接运行会作为临时题，保存新修订后才会更新题库。固定题集只收录已保存且有规则的题目。题集列表和运行历史各提供最近 50 条。
- 已保存用例一次可选 500 题，单题可重复 1 到 5 次。自动按最多 50 题和 100 试次分段，整批统一汇总。临时题初跑上限为 50 题和 100 试次。每次执行都新建会话，使用执行 ID 作 requestId。用户预期不会发送给模型。批次快照包括实际请求、规则版本、配置的构建及端口、题目和修订、重复策略、父批次与执行来源。
- 仅收到合法的 start 和完整 done 后，按 sessionId、turnId、attemptNo、问题与答案核对持久化会话。通过区分大小写的子串规则逐条判断。PASS 表示已配置的规则通过。语义金标还要求模型判分。无任何规则或缺少会话对账证据为 UNKNOWN。传输、协议或执行错误为 ERROR。已判定通过率以 PASS + FAIL 为分母，未判定和错误单列。
- 批次内串行运行。取消后停止派发，在途请求正常收尾。执行超时或进程失联不自动重发，超过 150 秒的失联记录会标为错误。排查下游执行状态后再决定是否复测。
- 复测仅选取 FAIL / ERROR，创建关联子批次，保留原结果。整批重跑使用原始修订和重复次数，同条件下按顺序比对通过与失败变化。样本不一致不计算整批提升。不同批次之间不共享会话。
- 诊断记录由原平台异步写入，可能尚未到达、已过期或权限不足。工作台只跳转到对应轮次及尝试，不拿其他记录替代。

## 接口与验收边界

本机接口前缀为 /aqp/v1。脚本使用工作台 HTTP Basic 身份，浏览器使用登录会话。POST 使用 JSON、X-AQP: 1。保存用例、固定题集和发起运行分别传入唯一 UUID 格式的 Idempotency-Key，同一次请求重试复用原键。

| 方法与路径 | 作用 |
|---|---|
| GET /target | 读取配置的目标与规则版本 |
| GET /cases、POST /cases | 读取最新修订、创建用例或基于当前修订另存 |
| GET /suites、POST /suites | 读取或保存日常回归固定题集 |
| POST /runs/plan、POST /runs | 预检并生成完整计划摘要、重验并提交执行 |
| GET /runs、GET /runs/{id}、POST /runs/{id}:cancel | 读取历史、刷新进度与报告、取消 |
| GET /trials/{id}/evidence | 读取本次执行的问答、断言及诊断引用 |

新接口和适用范围见 [V2.2 实现说明](PHASE1.md)。尚无企业身份和多租户隔离、权威业务终态、生产发布门禁和生产容量验收。固定题集不等同于经独立审核的金标集。通过本机测试不能作为上线依据。
