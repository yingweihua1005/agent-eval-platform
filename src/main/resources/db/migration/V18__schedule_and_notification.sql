-- 定时评测与结果通知。发起器只负责往现有队列写入批次，消费仍由 RunWorker 完成。
-- 通知只投递摘要和报告地址，绝不携带问答正文、知识证据、口令或签名回执。
-- 事件判定只读取已落库的执行事实，不调用被测 Agent 或裁判，因此判定结果可复现、不随外部环境漂移。

-- 定时计划：每行定义一个按 Cron 自动发起回归批次的规则。
CREATE TABLE aqp_schedule (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '自增行号',
    name VARCHAR(80) NOT NULL COMMENT '计划名称，用于列表展示和通知标题',
    selection VARCHAR(20) NOT NULL COMMENT '回归范围，BASE_CASE 基础业务、BAD_CASE 历史问题、FULL_REGRESSION 全量回归',
    cron VARCHAR(120) NOT NULL COMMENT 'Spring Cron 表达式，秒级六段',
    timezone VARCHAR(40) NOT NULL DEFAULT 'Asia/Shanghai' COMMENT '解析 Cron 所用时区标识，变更后下次执行时间随之重算',
    enabled TINYINT NOT NULL DEFAULT 1 COMMENT '是否启用，零表示暂停且不再计算下次执行时间',
    version_id CHAR(36) NULL COMMENT '固定使用的冻结部署版本编号，空表示每次执行时读取默认目标',
    next_fire DATETIME(3) NULL COMMENT '下次执行时间，暂停或尚未计算时为空',
    last_fire DATETIME(3) NULL COMMENT '上次发起的时间，未发起过为空',
    last_run_id CHAR(36) NULL COMMENT '上次发起产生的批次编号，提交失败时为空',
    last_status VARCHAR(16) NOT NULL DEFAULT 'NEVER' COMMENT '上次发起结果，NEVER 未执行、DISPATCHED 已入队、SKIPPED 已跳过、FAILED 失败',
    last_message VARCHAR(500) NULL COMMENT '上次跳过或失败的原因，供页面展示，成功时为空',
    fire_count BIGINT NOT NULL DEFAULT 0 COMMENT '累计成功发起次数，用于识别从未生效的计划',
    actor VARCHAR(40) NOT NULL COMMENT '创建或最近修改该计划的账号',
    revision BIGINT NOT NULL DEFAULT 1 COMMENT '编辑版本，防止覆盖他人修改',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '最近修改时间',
    UNIQUE KEY uq_schedule_name(name),
    INDEX ix_schedule_due(enabled,next_fire)
) COMMENT='定时评测计划，每行定义一个按 Cron 自动发起回归批次的规则';

-- 通知渠道：接收地址只允许本机回环，平台本身不监听外部地址，不应成为外发通道。
CREATE TABLE aqp_notification_channel (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '自增行号',
    name VARCHAR(80) NOT NULL COMMENT '渠道名称，用于列表展示和投递记录',
    kind VARCHAR(20) NOT NULL COMMENT '渠道类型，WEBHOOK 为唯一已实现类型，预留扩展',
    endpoint VARCHAR(500) NOT NULL COMMENT '接收地址，仅允许本机回环地址，禁止携带用户信息、查询参数和片段',
    secret VARCHAR(200) NULL COMMENT '签名密钥原文，仅写入和投递时使用，接口读取一律返回空值',
    events VARCHAR(300) NOT NULL COMMENT '订阅事件清单，逗号分隔，取值见 aqp_notification_log 的 event 列',
    enabled TINYINT NOT NULL DEFAULT 1 COMMENT '是否启用，零表示保留配置但不再投递',
    failure_count INT NOT NULL DEFAULT 0 COMMENT '连续投递失败次数，达到阈值后自动暂停渠道',
    actor VARCHAR(40) NOT NULL COMMENT '创建或最近修改该渠道的账号',
    revision BIGINT NOT NULL DEFAULT 1 COMMENT '编辑版本，防止覆盖他人修改',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '最近修改时间',
    UNIQUE KEY uq_channel_name(name)
) COMMENT='结果通知渠道，每行定义一个接收评测事件摘要的本机地址';

-- 投递记录：登记与发送分离，登记幂等、发送可重试，两者不共用一次事务。
CREATE TABLE aqp_notification_log (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '自增行号',
    channel_id BIGINT NOT NULL COMMENT '投递渠道编号，关联 aqp_notification_channel.id',
    event VARCHAR(40) NOT NULL COMMENT '事件类型，RUN_DONE 批次已完成、RUN_FAILED 存在失败或执行错误、RUN_CANCELLED 批次已取消、VERIFY_PENDING 调用待核实、SCHEDULE_SKIPPED 定时跳过',
    dedupe_key VARCHAR(160) NOT NULL COMMENT '幂等键，同一渠道同一事件同一对象只登记一次',
    run_id CHAR(36) NULL COMMENT '关联批次编号，与批次无关的事件为空',
    status VARCHAR(16) NOT NULL COMMENT '投递结果，PENDING 待投递、SENT 已送达、FAILED 失败、SKIPPED 已跳过',
    http_status INT NULL COMMENT '接收方返回的 HTTP 状态码，未取得响应时为空',
    attempt INT NOT NULL DEFAULT 0 COMMENT '已尝试次数，同时充当领取凭证，每次领取先自增再联网',
    next_attempt_at DATETIME(3) NULL COMMENT '下次可领取时间，领取时按退避写入，成功或放弃后不再使用',
    payload JSON NULL COMMENT '已登记的摘要内容，不含问答正文、知识证据、口令或签名回执',
    error VARCHAR(500) NULL COMMENT '投递失败原因，成功时为空',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '首次登记时间',
    sent_at DATETIME(3) NULL COMMENT '成功送达时间，未送达为空',
    UNIQUE KEY uq_notification_dedupe(channel_id,dedupe_key),
    INDEX ix_notification_due(status,next_attempt_at),
    INDEX ix_notification_run(run_id)
) COMMENT='通知投递记录，每行登记一次投递尝试及其结果，用于幂等、重试和排查';

-- 事件判定水位：判定与投递必须分离。判定只做一次并留下标记，投递可按渠道反复重试。
-- 没有水位列时，任何渠道订阅变更都会让扫描器重新判定历史批次，判定结果还会随外部环境漂移。
ALTER TABLE aqp_run
    ADD COLUMN events_judged DATETIME(3) NULL COMMENT '通知事件判定时间，为空表示尚未判定，仅终态批次会被判定',
    ADD INDEX ix_run_unjudged(status,events_judged);

-- 存量终态批次不补发通知，避免升级后一次性推送全部历史结果。升级期间仍在执行的批次保持未判定。
UPDATE aqp_run SET events_judged=NOW(3) WHERE status IN ('DONE','CANCELLED');
