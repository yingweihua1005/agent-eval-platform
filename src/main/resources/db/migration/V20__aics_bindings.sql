ALTER TABLE aqp_execution_attempt
 ADD COLUMN judge_binding CHAR(64) NULL COMMENT '客服重判登记时批准的裁判版本和地址摘要';

CREATE TABLE aqp_eval_worker (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    worker_key CHAR(36) NOT NULL COMMENT '实例本次启动编号',
    agent_port INT NOT NULL COMMENT '客服回环端口',
    build_ref CHAR(64) NOT NULL COMMENT '客服部署构建',
    manifest_digest CHAR(64) NOT NULL COMMENT '已核验清单原文摘要',
    rule_binding CHAR(64) NOT NULL COMMENT '纯规则运行身份摘要',
    gold_binding CHAR(64) NOT NULL COMMENT '行为题运行身份摘要',
    judge_version VARCHAR(256) NOT NULL COMMENT '当前裁判版本',
    expires_at DATETIME(3) NOT NULL COMMENT '数据库时钟下的健康截止时间',
    PRIMARY KEY(id), UNIQUE KEY uq_eval_worker(worker_key),
    KEY idx_eval_worker_target(agent_port,build_ref,expires_at)
) COMMENT='客服执行器短期健康能力';

CREATE TABLE aqp_agent_binding (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    trial_id CHAR(36) NOT NULL COMMENT '平台试次编号',
    run_id CHAR(36) NOT NULL COMMENT '原批次编号',
    project_key VARCHAR(128) NOT NULL COMMENT '评测项目',
    target_key VARCHAR(128) NOT NULL COMMENT '客服目标',
    principal_ref VARCHAR(128) NOT NULL COMMENT '授权主体引用',
    grant_version BIGINT NOT NULL COMMENT '冻结授权版本',
    manifest_digest CHAR(64) NOT NULL COMMENT '清单原文摘要',
    acceptance VARCHAR(16) NOT NULL DEFAULT 'UNKNOWN' COMMENT '提交受理事实',
    reason VARCHAR(40) NULL COMMENT '协议处理结果',
    turn_ref VARCHAR(19) NULL COMMENT '客服轮次引用',
    session_ref VARCHAR(19) NULL COMMENT '隔离会话引用',
    execution_ref CHAR(36) NULL COMMENT '唯一执行引用',
    verification_state VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT '回执核验状态',
    delivery_state VARCHAR(16) NOT NULL DEFAULT 'UNOBSERVED' COMMENT '终帧接收情况',
    expires_at DATETIME(3) NULL COMMENT '原件到期时间，UTC',
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '最后更新时间',
    PRIMARY KEY(id), UNIQUE KEY uq_binding_trial(trial_id),
    UNIQUE KEY uq_binding_execution(target_key,execution_ref),
    KEY idx_binding_expiry(verification_state,expires_at,id),
    FOREIGN KEY (trial_id) REFERENCES aqp_trial(trial_id)
) COMMENT='客服试次独立绑定及核验记录';
