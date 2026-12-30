-- 独立人工判定只追加，不回写机器判分，也不改变全量回归资格。
CREATE TABLE aqp_inspection (
    kind VARCHAR(12) NOT NULL, source_id CHAR(36) NOT NULL,
    decision VARCHAR(12) NOT NULL, reason VARCHAR(1000) NOT NULL,
    actor VARCHAR(40) NOT NULL, created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY(kind,source_id), INDEX(created_at)
);
-- 仅接受主动提交的脱敏已结束接管摘要，不连接坐席生产系统。
CREATE TABLE aqp_handoff (
    id CHAR(36) PRIMARY KEY, alias_code VARCHAR(64) NOT NULL UNIQUE,
    question VARCHAR(2000) NOT NULL, answer VARCHAR(4000) NOT NULL,
    actor VARCHAR(40) NOT NULL, created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);
-- 业务实验预先绑定实际分流版本，沿用线上策略的并发校验。
CREATE TABLE aqp_experiment (
    version BIGINT PRIMARY KEY, title VARCHAR(100) NOT NULL,
    metric VARCHAR(20) NOT NULL, minimum INT NOT NULL, days INT NOT NULL,
    hypothesis VARCHAR(500) NOT NULL, actor VARCHAR(40) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    FOREIGN KEY(version) REFERENCES aqp_policy(version)
);
