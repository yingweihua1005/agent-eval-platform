CREATE TABLE aqp_category (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '自增行号',
    name VARCHAR(100) NOT NULL UNIQUE COMMENT '本项目业务分类路径，停用后保留历史名称',
    enabled BOOLEAN NOT NULL DEFAULT TRUE COMMENT '是否允许新修订引用',
    actor VARCHAR(40) NOT NULL COMMENT '最近维护人',
    changed_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '最近维护时间'
) COMMENT='用例业务分类，每行一条项目内分类路径';

ALTER TABLE aqp_case_revision ADD COLUMN disabled BOOLEAN NOT NULL DEFAULT FALSE COMMENT '该修订是否手工停用，不改变历史快照';

CREATE TABLE aqp_judge_policy (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '自增行号',
    version BIGINT NOT NULL UNIQUE COMMENT '本项目裁判配置版本，发布后不修改',
    config JSON NOT NULL COMMENT '模型、维度、阈值、提示词和时限，不含密钥',
    actor VARCHAR(40) NOT NULL COMMENT '发布人，初始配置由系统写入',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '发布时间'
) COMMENT='裁判配置历史，每次发布一行';

CREATE TABLE aqp_issue_action (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '自增行号兼并发校验序号',
    issue_id CHAR(36) NOT NULL COMMENT '关联问题编号',
    action VARCHAR(20) NOT NULL COMMENT '登记、确认、开始修复、提交复验、关闭、复发或更新信息',
    title VARCHAR(120) NOT NULL COMMENT '问题标题',
    category VARCHAR(60) NOT NULL COMMENT '归因分类',
    severity VARCHAR(4) NOT NULL COMMENT '问题严重程度 P0 到 P3',
    owner_name VARCHAR(40) NOT NULL COMMENT '当时的项目成员登录名',
    note VARCHAR(1000) NOT NULL COMMENT '根因、修复说明、关闭依据或复发试次',
    fix_version VARCHAR(120) NULL COMMENT '提交复验时的修复标识，未提交为空',
    actor VARCHAR(40) NOT NULL COMMENT '操作人或自动复发记录来源',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '操作时间',
    INDEX ix_issue_action(issue_id,id)
) COMMENT='问题的追加操作记录，复验和全量结论仍以实际批次为准';

CREATE TABLE aqp_business_check (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '自增行号',
    trial_id CHAR(36) NOT NULL COMMENT '被核验的原始试次编号',
    result VARCHAR(12) NOT NULL COMMENT '本次业务判定，缺账本为 UNKNOWN',
    reason VARCHAR(500) NOT NULL COMMENT '核验依据或无法核验原因',
    evidence JSON NULL COMMENT '验签通过的业务回执，未获得时为空',
    actor VARCHAR(40) NOT NULL COMMENT '发起补充核验的成员',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '核验时间',
    INDEX ix_business_trial(trial_id,id)
) COMMENT='延迟业务回执的独立核验，不改写原报告';

CREATE TABLE aqp_case_action (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '自增行号',
    case_id CHAR(36) NOT NULL COMMENT '业务题号',
    revision INT NOT NULL COMMENT '启停针对的精确修订',
    state VARCHAR(16) NOT NULL COMMENT '本次启用或停用',
    actor VARCHAR(40) NOT NULL COMMENT '项目操作人',
    remark VARCHAR(512) NOT NULL COMMENT '启停依据',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '操作时间',
    INDEX ix_case_action(case_id,revision,id)
) COMMENT='修订启停历史，未送审的草稿也能独立追溯';
