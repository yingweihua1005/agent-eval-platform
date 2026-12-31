# 客服平台单轮评测接入

本分支通过 AICS-EVAL/1 对接 ai-cs-platform 的评测分支。默认协议仍为 agent-learning。单个工作台进程绑定一个项目和一个真实回环目标。该分支尚未完成真实双端验收。

## 本轮实施状态

客服侧 V18 追加终态登记，评测侧 V20 新增独立执行绑定、健康实例表和重判裁判绑定。均为待应用迁移。先核实评测库 V18 调度变更的合入顺序，再按 V19、V20 升级。不得把客服侧的 V18 用于评测库。

工作台通过 GET /aqp/v1/runs/{id}/queue 展示阻塞原因和已观测的终帧收发数。PAUSED 需启用原目标，DAILY_BUDGET 等待数据库次日或调整额度。WAITING_TARGET 和 VERSION_DRIFT 需恢复匹配的端口、构建、清单与裁判绑定。相同原因连续 1800 秒后由巡检取消尚未领取的题。终帧计数不包含从未观察 SSE 的题目。

签名与存储使用独立密钥。正常轮换允许配置一代历史只读密钥，禁止复用代号。签发前先排空旧代次待封存记录，再同步切换客服签名代次与评测验签配置。无法核实历史清单、授权主体、执行引用或原件时拒绝重判。旧版试次不补造绑定。

- 历史签名使用 AQP_AICS_PREVIOUS_KEY_ID 和 AQP_AICS_PREVIOUS_SIGNING_KEY。AQP_AICS_REVOKED_KEY_IDS 为逗号分隔的禁用代号。
- 存储使用 AQP_AICS_STORAGE_KEY_ID，未指定或无代号旧件归 initial。历史代次使用 AQP_AICS_PREVIOUS_STORAGE_KEY_ID 和 AQP_AICS_PREVIOUS_STORAGE_KEY。AQP_AICS_REVOKED_STORAGE_IDS 为逗号分隔的禁用代号。
- 配置通过受控环境变量注入并重启生效。原件保留时间按首次执行的绝对截止计算。重判不创建第二份密文。要单独核实主库、备份、导出和客服会话内容的清理覆盖。

## 部署与回退

第二轮整改按配套客服仓 docs/superpowers/plans/2026-12-31-r5-evaluation-remediation.md 实施。新增绑定迁移 V20 需排在调度 V18 和执行日志 V19 之后。

1. 保持现有旧协议项目不变。核对获准独立控制库的名称、Flyway 历史、在途任务及可恢复备份。V19 为执行日志添加时限、租约、投影摘要与保留期，为批次添加巡检字段。V18 由在研调度功能预留，本分支不含它。两项都要上线时必须先合并并按 V18、V19 顺序迁移，禁止让自动迁移抢先越过 V18。核验自增列、表列注释、原有编号、历史关联和旧报告。
2. 使用已授权的项目编号，与客服侧管理员核对租户、账号、环境、目标和授权代次。客服侧应用 V17 后才有专用授权表。服务端必须从已登记的可执行 JAR 运行。普通项目的服务或库不能代用。
3. 以下均是部署环境变量，凭据由密钥管理系统注入。不要把明文写进题库、计划、审批、命令历史或日志。

| 配置 | 取值与约束 |
|---|---|
| AQP_AGENT_PROTOCOL | AICS-EVAL/1。未知值启动失败 |
| AQP_DB_NAME、AQP_DB_PORT、AQP_DB_USER、AQP_DB_PASSWORD | 真实独立控制库，不允许默认 aqp_control。保留原工作台 AQP_PASSWORD 等认证配置 |
| AQP_AGENT_PORT、AQP_AGENT_USER、AQP_AGENT_PASSWORD | 127.0.0.1 上客服端口 7070 及专用账号。AQP_COMPARE_TARGETS 留空，关闭 AQP_SIMULATION |
| AQP_BUILD | 客服可执行 JAR 的 SHA-256 小写十六进制，64 位 |
| AQP_AICS_PROJECT_KEY、AQP_AICS_TARGET_KEY | 真实 aqp_project.project_key 与两端配置的稳定目标别名。目标另按授权端口登记 |
| AQP_AICS_TENANT_ID、AQP_AICS_PRINCIPAL_REF、AQP_AICS_ENVIRONMENT | 客服租户数字编号、授权主体别名、独立环境标识 |
| AQP_AICS_CHANNEL、AQP_AICS_KEY_ID、AQP_AICS_SIGNING_KEY | 对齐客服通道、签名密钥编号和 Base64 密钥。通道独立于签名密钥 |
| AQP_AICS_STORAGE_KEY | 仅评测侧使用的独立 32 字节随机密钥，Base64 编码。多副本一致。不要直接更换仍有有效原件的密钥 |
| AQP_AICS_JUDGE_URL | 默认不配置。仅在完成外发和留存审批后配置，须与 AQP_JUDGE_URL 完全一致。另须真实裁判凭据、已发布的匹配模型策略与审核通过的行为题，维度限 relevance、compliant |

4. 在目标管理登记端口，探测、冻结真实清单并启用。未登记或停用的客服端口不能运行。提交前核对目标、判据和批次规模。只允许单轮，关闭旧在线质检交换、对比实验和修复验证。回退先暂停新运行，清点已派发调用，核账后撤销客服专用授权。保留原库与历史只读证据，禁止以切换协议的方式重投旧试次。

## 首批核对

- 从已批准的真实样本分别挑选普通回答、输入拦截和待补信息三类。只发送问题文本与幂等键。工作台可编辑 aics.expectedInputGuard、expectedOutputGuard、expectedAnswerTypes、expectedRouteActions。省略不检查，动作空数组要求实际无动作，ASK 与回答形式 NORMAL 可以同时出现。文本及行为题未声明类型时默认接受 NORMAL、CLARIFY。缺证不当作通过。
- 先登录并读取 /api/evaluation/manifest。对照原文摘要与计划，确认构建、主提示和守卫版本。每个 trialId 只允许一次 POST /api/turns。中断后按原序号续读 SSE，并按 trialId 查询受理、轮次终态和签名原件。一次只读恢复窗口最多 30 秒。核账未果查 VERIFY，禁止用新试次自动重问。
- 核对 aqp_execution_attempt 的阶段、原执行截止、租约和核账次数。客服原答与回执在 reply 中通过 AES-GCM 加密并绑定项目和试次。首判、重判和明细均需校验原件，失效后拒绝。默认保留 14 天，到期批量清除已完成原答。明细仅展示通过内容检查的答复。报告不复制签名信封。
- 核对 aics-metrics-v1 的 M14、M19、M20 样本和缺报。M19 包含排队与判分，M20 仅完整计量参与合计。其余指标标记不支持。禁止据此出具上线建议。

## 恢复与重放约束

- ANSWERED 接管保留尚有效的原执行截止，核账窗口不截断剩余裁判预算。过期后直接本地收口，不再访问旧端口。JUDGING 中断后进入 VERIFY，核账完成后可按首次 RUN 原件、独立绑定和当前授权重判，展示轨迹为空不能替代验签。
- 带 parentId 的重跑必须检查父试次。整批重跑要求全部来源有效，部分复测只检查所选来源。预检、正式提交和派发登记都重新检查。无独立绑定、无有效原件、过期或还在等待人工核账的来源均不能自动重放。
- 已经封存的旧清单和回执均按原文核验。历史密钥配置只验证过本地存储轮换与禁用，尚须验证两端滚动部署、紧急撤销和备份恢复。

## 已验证与未验证

本地 Maven 测试 53 项通过，包括签名向量、加密原件跨试次拒绝、守卫和多重动作、SSE 断点和用量缺失。没有应用控制库迁移，尚未通过真实目标联调或双副本验收。正式启用前按客服仓 openspec/changes/r5-agent-evaluation/tasks.md 核验 32 个场景。还需完成密钥轮换、跨系统销毁和恢复验证、撤权时效、诊断及逐调用版本覆盖、故障注入和完整报告口径验收。当前外发字段检查不能替代数据审批，未完成审批时保持裁判关闭。
