-- 目标只绑定部署白名单中的回环端口。禁用保留历史，切换部署后必须重新采集签名。
CREATE TABLE aqp_eval_target (
    id CHAR(36) PRIMARY KEY,
    name VARCHAR(80) NOT NULL UNIQUE,
    port INT NOT NULL UNIQUE,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    generation INT NOT NULL DEFAULT 1,
    actor VARCHAR(64) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);
-- 长文本逐字保留签名覆盖的原始 JSON，不使用 MySQL JSON 重排。
CREATE TABLE aqp_target_version (
    id CHAR(36) PRIMARY KEY,
    target_id CHAR(36) NOT NULL,
    target_name VARCHAR(80) NOT NULL,
    port INT NOT NULL,
    label VARCHAR(80) NOT NULL,
    note VARCHAR(500) NOT NULL,
    manifest LONGTEXT NOT NULL,
    actor VARCHAR(64) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (target_id,label),
    FOREIGN KEY(target_id) REFERENCES aqp_eval_target(id)
);
-- 两个分支和配对关系在同一事务写入，实验编号同时作为整对提交的幂等键。
CREATE TABLE aqp_duel (
    id CHAR(36) PRIMARY KEY,
    title VARCHAR(100) NOT NULL,
    baseline CHAR(36) NOT NULL,
    candidate CHAR(36) NOT NULL,
    base_run CHAR(36) NOT NULL UNIQUE,
    next_run CHAR(36) NOT NULL UNIQUE,
    plan_digest CHAR(64) NOT NULL,
    definition JSON NOT NULL,
    actor VARCHAR(64) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    FOREIGN KEY(baseline) REFERENCES aqp_target_version(id),
    FOREIGN KEY(candidate) REFERENCES aqp_target_version(id),
    FOREIGN KEY(base_run) REFERENCES aqp_run(run_id),
    FOREIGN KEY(next_run) REFERENCES aqp_run(run_id),
    INDEX(created_at)
);
