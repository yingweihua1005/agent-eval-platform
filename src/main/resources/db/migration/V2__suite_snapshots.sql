-- 日常回归快照独立于后续用例修订，不具备发布或金标认证语义。
CREATE TABLE aqp_suite_snapshot (
    snapshot_id CHAR(36) PRIMARY KEY,
    title VARCHAR(80) NOT NULL,
    items JSON NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX (created_at)
);
