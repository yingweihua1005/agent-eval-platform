-- 每库一个项目。以项目行串行化发起调用前的短事务，等待外部结果时不持锁。
ALTER TABLE aqp_project
    ADD COLUMN daily_agent INT NOT NULL DEFAULT 2500 COMMENT '每日 Agent 问答派发上限，零暂停新问答',
    ADD COLUMN daily_judge INT NOT NULL DEFAULT 2500 COMMENT '每日裁判派发上限，含重判及在线质检，零暂停',
    ADD COLUMN batch_limit INT NOT NULL DEFAULT 2500 COMMENT '单一评测批次可展开的最大试次数，双版本按总数核对';

CREATE TABLE aqp_execution_attempt (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '执行尝试自增编号',
    intent_key CHAR(36) NOT NULL COMMENT '执行取试次号，重判取提交键，在线评分取独立操作号',
    kind VARCHAR(12) NOT NULL COMMENT '执行类型，RUN 首判、REGRADE 原答重判、ONLINE 在线裁判',
    trial_id CHAR(36) NULL COMMENT '原试次业务编号，线上评分为空',
    turn_id VARCHAR(128) NULL COMMENT '在线质检轮次，离线任务为空',
    actor VARCHAR(40) NULL COMMENT '发起人，历史来源未知时为空',
    owner_key CHAR(36) NOT NULL COMMENT '本次领取凭证，接管后旧执行器无法再派发或写回',
    stage VARCHAR(16) NOT NULL COMMENT '领取、问答、已存回答、裁判、已存结果、完成、异常或待核实',
    problem VARCHAR(32) NULL COMMENT '异常环节，正常时为空',
    reason VARCHAR(500) NULL COMMENT '可对外展示的异常原因，不记录原始请求或密钥',
    deadline DATETIME(3) NOT NULL COMMENT '本轮执行的整体截止时间，按数据库时钟',
    agent_at DATETIME(3) NULL COMMENT '问答派发登记时间，未登记为空，未知结果也占额度',
    judge_at DATETIME(3) NULL COMMENT '裁判派发登记时间，未登记为空，未知结果也占额度',
    reply JSON NULL COMMENT '评分前保存的回答及核验证据，重判引用原记录、无回答时为空',
    scored JSON NULL COMMENT '已完成评分待写回的短期检查点，写回后清空',
    agent_tokens BIGINT NULL COMMENT 'Agent 实际上报的输入输出令牌合计，未完整上报为空',
    judge_tokens BIGINT NULL COMMENT '裁判实际上报的输入输出令牌合计，未上报为空',
    started_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '首次领取时间',
    finished_at DATETIME(3) NULL COMMENT '处理终止时间，仍在执行时为空',
    checked_by VARCHAR(40) NULL COMMENT '人工核账人，未核实时为空',
    check_note VARCHAR(300) NULL COMMENT '人工核账依据与结论，不修改历史评测结果',
    UNIQUE KEY uq_attempt(kind,intent_key),
    INDEX ix_expiry(finished_at,deadline),
    UNIQUE KEY uq_owner(owner_key),
    INDEX ix_trial(trial_id,kind),
    INDEX ix_agent_day(agent_at),
    INDEX ix_judge_day(judge_at),
    FOREIGN KEY (trial_id) REFERENCES aqp_trial(trial_id)
) COMMENT='每行登记一次离线执行、原答重判或在线裁判，保留调用边界和核账记录';
