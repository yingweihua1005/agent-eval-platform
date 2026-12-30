# Agent 评测平台独立部署手册

[平台首页](../README.md) · [V2.2 需求](evaluation-review/v2.2/01-requirements.html) · [功能清单](evaluation-review/v2.2/03-feature-list.html) · [交互样稿](evaluation-review/v2.2/05-ui-design.html) · [最终实现基线](evaluation-review/v2.2/08-implementation-baseline.html) · [本次实测](split-acceptance.md)

## 1　交付边界

| 工作 | 独立后的落点 |
|---|---|
| 工程目录 | WorkBuddy 下两个平级目录。各有 pom.xml、src、独立 JAR。IDEA 直接分别打开根目录。 |
| 版本管理 | agent-eval-platform 独立 .git，main 保存可交付版本，feature/standalone 保留拆分开发记录。没有子模块、工作树共享或远端推送。 |
| 规范 | [开发规则](../AGENTS.md)。JDK 21、Spring Boot 3.5.16、MyBatis-Plus 3.5.18、Flyway、MySQL、Actuator、Lombok。业务依赖保持原样。 |
| 配置 | [模板](../.env.example) 和 [启动器](../scripts/start.py)。控制身份、裁判、数据库与目标端口分别配置，不自动读取其他仓库的 .env。 |
| 脚本 | scripts 放真实验收、启动与复算。scripts/legacy 保留历史测试，解析可选 AGENT_PROJECT 以查找旧辅助脚本。其内含模拟依赖，禁止将其结果用于真实验收。 |
| 文档 | docs/evaluation-review 内含各版评审、V2.2 和基线。PHASE1、PHASE2 系列记录实现演进。历史资料中的旧版本和测试数字不可替代当前实测。 |
| 协议 | 两仓通过回环 HTTP、SSE 与签名清单通信。独立分发不要求本机存在另一个源码目录。 |
| 验收 | 专属空库、真实 Agent 和 DeepSeek、Chrome 双身份、原始报告复算、全量数据库还原及对照。 |

主工程保留业务编排、执行工具、检索、记忆、状态、诊断、授权交换、回执和导航。控制端不引入 Agent 的 Java 包，不直查业务库来判分。运行真实评测仍需要兼容的 Agent 服务。现阶段限定同机回环，异机部署需要另行设计授权、传输保护和地址发现。不要通过对公网开放端口来实现跨机器调用。

## 2　独立构建与启动

在 agent-eval-platform 根目录执行。需要有兼容的 JDK 21 和 Maven。若本机已有全部依赖，可额外使用 Maven 离线参数 -o。

~~~bash
mvn -DskipTests package
umask 077
mkdir -p local
cp -n .env.example local/aqp.env
chmod 600 local/aqp.env
~~~

先准备好专用配置，再执行下列命令。文件逐行使用 KEY=原值，不使用 export、引号、命令替换或行尾注释。可将需要从安全环境注入的变量整行移出文件。文件中的值优先。启动器只传递列明的控制变量和必要的系统变量，明确关闭模拟。--check 仅做静态校验。正式启动前必须复查数据库地址，避免误接历史项目。

~~~bash
python3 -B scripts/start.py --env local/aqp.env --check
python3 -B scripts/start.py --env local/aqp.env
~~~

1. 新项目先建立独立 MySQL 8 数据库和最小授权的专用用户。将 `AQP_DB_NAME` 设为实际库名，模板使用 `agent_eval_platform`，未设置时沿用 `aqp_control`。数据库主机限定本机，使用 AQP_DB_PORT、AQP_DB_USER、AQP_DB_PASSWORD。若要连接现有项目，复用原 schema 和原凭据，先做好备份。启动时 Flyway 会执行待应用的迁移。升级前请阅读 [V12 字段映射与停服步骤](schema-v12.md)，不允许清库初始化。每个项目用独立的控制库。
2. AQP_PORT 为本服务端口。个人身份由管理员在[系统管理](project-access.md)分配。供脚本使用的 evaluator 和 reviewer 沿用不同的高强度口令。AQP_AGENT_USER、AQP_AGENT_PASSWORD 是被测端身份，勿与工作台身份混用。
3. 在 Agent 端按其运维手册配置模型、独立业务库和 Redis、知识服务、MCP、登录用户和 AGENT_DIAGNOSTICS_ENABLED。AQP_REVIEW_USERS 仅限制离线回归身份，在线账号由平台管理员在「线上质量 → 抽检策略」中按登录名授权。可在 Agent 环境设置 AQP_PORT，仅用于展示工作台入口。主应用无需 Maven 安装评测工程。
4. AQP_ISOLATED_ENV、AQP_RECEIPT_KEY、AQP_CHANNEL_KEY 由两端共享，通道与回执分别用至少 32 字符的独立随机秘密。不得写入仓库、命令行参数、日志或报告。保留安全备份，轮换后须重新确认历史回执可核验范围。
5. 在被测制品位置用 shasum -a 256 计算每个实际 Agent JAR 的完整摘要。AQP_BUILD 对应默认端口 AQP_AGENT_PORT 的制品，AQP_COMPARE_TARGETS 填额外端口和摘要，格式为 端口=64位小写摘要，逗号分隔。两个业务端分用独立会话库和 Redis。控制服务本身不用 Redis。诊断链接须另行登录 Agent。
6. AQP_JUDGE_URL 为完整的 HTTPS 裁判接口，AQP_JUDGE_MODEL 为真实授权模型，AQP_JUDGE_KEY 仅注入控制进程。裁判按需收到脱敏题面、判据和证据。启动器要求完整真实配置。原有直接以 java -jar 启动和单靶场工作流保持兼容。
7. 浏览器访问 http://127.0.0.1:8091/，替换为实际 AQP_PORT。进入「评测目标与版本」，登记授权端口，查看部署清单并冻结。若裁判不可达、清单漂移或签名失败，保留失败记录，排查依赖后按原条件另起任务。

## 3　跨仓协议与兼容性

| 生产方 | 消费方和用途 | 核验边界 |
|---|---|---|
| Agent 的 GET /api/evaluation/access | 聊天页、监控页展示工作台链接 | 返回本机配置端口，未开启时隐藏。不透传身份。 |
| Agent 的 GET /api/evaluation/manifest | TargetFleet、AskSseClient、FrozenTargets 获取版本 | 在授权端口核对 Agent 身份、X-AQP-Channel、制品 SHA-256、隔离域和签名。manifest-v2 签名原文，execution-profile-v2 与 main-prompt-v1 负责配置及提示词版本。 |
| Agent 的 POST /api/ask | AskSseClient 发起 SSE 请求，RunWorker 执行试次 | 题面和运行标识进入受测端，金标不发给受测 Agent。核验真实来源、轮次、构建、快照及 aqp-v2 回执。重放、异常、缺证必须单列。 |
| Agent 的 GET /api/diagnostics/turns/{turnId} | 单轮诊断及报告取证 | 使用实际执行端口和试次。当前实例无法验签时只读已有历史。 |
| Agent 的 POST /api/evaluation/exchange | QualityWorker 周期交换抽样策略与样本 | 下发抽检和实验版本，重取未确认事件。平台事务提交后按事件编号确认。 |
| DeepSeek 的 chat/completions | ModelJudge 接收结构化裁判结果 | 记录版本、账单请求、证据和原判。重判另存，不覆盖原判。 |

控制端内部从 controller、dto 到 service/impl、repository、runner、client、grader 分层。浏览器使用同源会话。API 前缀 /aqp/v1，脚本使用独立身份和 X-AQP 写请求头。服务端生成冻结内容与摘要，提交带 Idempotency-Key。重试必须原键原参数。跨实例使用同一控制库、靶场配置与签名身份，不共享浏览器会话。详细字段见 [执行协议](../PHASE2.md) 和 [问题复验](../PHASE2-REMEDIATION.md)。

接口变更先明确生产方、消费方和协议版本，再验证旧数据可读与新请求拒绝策略。升级前停止派发并排空在途，先升级兼容 Agent，再切换控制端，重新核验版本。制品回退须核对 Flyway 兼容性与队列状态，禁止手工改写历史计划、判定或回执。

## 4　可重复的真实验收

真实脚本只操作本机。执行会新增用例和真实模型费用。使用专门的全新数据库，准备两套真实 Agent、两个共享控制库的控制实例、Chrome 与 Python Playwright。为复现本次工具对照，A 主助手不直接提供求和工具，B 主助手通过 AGENT_MAIN_MCP_TOOLS 增加 mcp-test-server__sum_amounts。只允许这项变化。不要授予真实订单写权限。

在进程环境中注入 AQP_PORT、AQP_PASSWORD、AQP_REVIEWER_PASSWORD、AQP_AGENT_PORT、AQP_CANDIDATE_PORT、AQP_PEER_PORT、AQP_EVIDENCE_DIR。后面三项分别为第二个 Agent 端口、第二个控制端口、本轮新建的私有证据目录。脚本不会读取启动配置文件。一个目录只代表一轮验收，不允许用 -O 禁用断言。

~~~bash
python3 -B scripts/accept_assets.py
python3 -B scripts/accept_versions.py
python3 -B scripts/accept_controls.py
python3 -B scripts/accept_closure.py
python3 -B scripts/accept_retrieval.py
python3 -B scripts/audit_live.py
python3 -B scripts/accept_online.py
~~~

- assets 检查数据为空，录入、JSONL 导入、JSON 导出、去重、双账号审核、冻结、金标及原回归。核对状态和真实账单后继续。
- versions 在真实界面登记、冻结、预检、运行、查看并下载。用真实裁判账单构造求和题。没有两份账单时停止，不能填示例数值。
- controls 检查越界操作、版本冲突、诊断和定位、旧入口双侧取消、真实重判与指标分页。取消仍须核对在途费用。
- closure 按实际业务失败建单、连续单项复现、换集派生、验证拒绝旧版、选版复验和全量。仅专用隔离库的完整通过报告会使用审核身份转待观察。阻断时停下分析。只有在人工确认需核对波动、属于其他保护项阻断时，才能显式调用 accept_closure.py --recheck 另跑一次。前次记录保留，范围和版本须相同，顺序变化单列。
- accept_retrieval 需额外设置 AQP_KB_GOLD_FILE 指向获授权的知识库原始 gold_cases.jsonl，读取 kb-aft-arbitration-003 标注，核查退回、再审和检索指标。
- accept_online 仅对独占服务、空抽检配置和专用登录名运行。提供 AQP_AGENT_USER、AQP_AGENT_PASSWORD、无敏感内容的 AQP_REVIEW_QUESTION、AQP_DEDICATED_CAPTURE=yes。管理员口令交互输入或通过 AQP_ADMIN_PASSWORD 注入，登录名通过 AQP_ADMIN_USER 指定。脚本发布至多一轮、五分钟有效的普通问答规则，在 finally 中按版本撤销，核实生效后做浏览器检查。进程被强行结束时请核对平台名单及实际同步状态。
- audit_live 核对每批的 21 项口径、每对变化、另一控制实例的结果与可信轮次。脚本只读真实业务数据，指标读取会按服务设计触发归档。它不能证明未配置的生产账本有效。离线可分别执行 python3 -B scripts/recompute_aqp.py 单批报告.json 与 python3 -B scripts/recompute_duel.py 对比报告.json。

## 5　数据保护

构建产物、密码、真实请求和 SQL 备份放在 Git 之外。历史结果依赖原数据库，移动源码不会迁移数据库。保留原始证据编号、配置版本、执行回执、制品及摘要。停止写入后按 schema 做一致性备份。还原到全新隔离库，经表数、逐表行数、用例修订、版本、批次、试次、问题及事件逐行对照后再讨论切换。恢复前必须单独确认数据库、账号、签名密钥、库的迁移版本与队列。不得将历史 JSON 当作已验签原执行写回。临时验收库不可替换已有控制库。删除工作目录或重新克隆前先将 local 与 .local-backups 做访问受限的独立备份。
