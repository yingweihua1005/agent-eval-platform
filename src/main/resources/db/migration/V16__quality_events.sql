CREATE TABLE aqp_sampling (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '抽检版本自增行号',
    agent_port INT NOT NULL COMMENT '主咨询 Agent 的授权端口',
    version BIGINT NOT NULL COMMENT '端口内单调递增的策略版本',
    config JSON NOT NULL COMMENT '授权账号、规则、优先级和每日限额',
    actor VARCHAR(40) NOT NULL COMMENT '变更管理员',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '策略发布时间',
    UNIQUE KEY uq_sampling(agent_port,version)
) COMMENT='线上抽检发布历史，一行对应一次保存';
CREATE TABLE aqp_quality_event (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '接收流水自增行号',
    event_key CHAR(36) NOT NULL UNIQUE COMMENT 'Agent 发出的唯一事件编号，用于幂等接收',
    agent_port INT NOT NULL COMMENT '事件来源端口',
    turn_id CHAR(36) NOT NULL COMMENT '原始问答轮次',
    attempt_no INT NOT NULL COMMENT '本次执行尝试序号',
    event_type VARCHAR(16) NOT NULL COMMENT '回答、异常或用户反馈',
    incident JSON NULL COMMENT '失败尝试的脱敏快照，同轮重试成功也不覆盖',
    sampling_version BIGINT NOT NULL COMMENT '该事件对应的抽检版本',
    seq_no BIGINT NOT NULL COMMENT 'Agent 库投递次序，仅用于同轮版本判断',
    rating INT NULL COMMENT '本次反馈分数，未反馈为空',
    resolved BOOLEAN NULL COMMENT '用户反馈是否解决，未反馈为空',
    occurred_ms BIGINT NOT NULL COMMENT '源端事件时间，毫秒时间戳',
    received_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '本库接收时间',
    confirmed_at DATETIME(3) NULL COMMENT 'Agent 已返回确认的时间，为空表示下次继续确认',
    INDEX ix_ack(agent_port,confirmed_at,id),
    INDEX ix_feedback(turn_id,id)
) COMMENT='接收及确认进度，一行对应一个原始事件，反馈历史不覆盖';
CREATE TABLE aqp_inspection_action (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '人工质检动作自增行号',
    kind VARCHAR(12) NOT NULL COMMENT '质检来源类型',
    source_id CHAR(36) NOT NULL COMMENT '来源轮次、试次或接管编号',
    action VARCHAR(12) NOT NULL COMMENT 'ASSIGN 指派、REQUEST 申请复核、REVIEW 追加复核',
    assignee VARCHAR(40) NULL COMMENT '指派审核员，其他动作为空',
    problem VARCHAR(40) NULL COMMENT '问题分类，非复核动作可为空',
    decision VARCHAR(12) NULL COMMENT '复核判定，非复核动作为空',
    reason VARCHAR(1000) NOT NULL COMMENT '操作说明或复核依据',
    actor VARCHAR(40) NOT NULL COMMENT '操作人账号',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '实际提交时间',
    INDEX ix_inspection(kind,source_id,id)
) COMMENT='人工质检指派、复核申请及追加纠正记录，每行一个动作';
ALTER TABLE aqp_inspection ADD COLUMN problem VARCHAR(40) NULL COMMENT '首判问题类别，历史数据为空';
ALTER TABLE aqp_sample ADD COLUMN occurred_ms BIGINT NULL COMMENT '原始轮次时间戳毫秒，旧数据使用接收时间',
    ADD COLUMN owner_tag CHAR(64) NULL COMMENT '授权用户不可逆代号，用于分组人数统计',
    ADD INDEX ix_sample_time(occurred_ms,id);
ALTER TABLE aqp_experiment ADD COLUMN deadline_ms BIGINT NULL COMMENT '实验独立生效的截止时刻，毫秒时间戳';
ALTER TABLE aqp_promotion ADD COLUMN context_json JSON NULL COMMENT '转用例时的对话背景、业务前提、判据和实际回答快照';
