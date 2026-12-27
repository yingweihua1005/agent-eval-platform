-- 仅供独立控制库使用。用例和批次保存不可变输入，重跑新建子批次。
CREATE TABLE aqp_case_revision (
    case_id CHAR(36) NOT NULL,
    intent_key CHAR(36) NOT NULL UNIQUE,
    revision INT NOT NULL,
    spec JSON NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (case_id, revision)
);
CREATE TABLE aqp_run (
    run_id CHAR(36) PRIMARY KEY,
    intent_key CHAR(36) NOT NULL UNIQUE,
    plan_digest CHAR(64) NOT NULL,
    plan JSON NOT NULL,
    parent_id CHAR(36),
    status VARCHAR(16) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    FOREIGN KEY (parent_id) REFERENCES aqp_run(run_id),
    INDEX (status, created_at),
    INDEX (created_at)
);
CREATE TABLE aqp_trial (
    trial_id CHAR(36) PRIMARY KEY,
    run_id CHAR(36) NOT NULL,
    position_no INT NOT NULL,
    spec JSON NOT NULL,
    status VARCHAR(16) NOT NULL,
    started_at TIMESTAMP(3),
    duration_ms BIGINT,
    result JSON,
    FOREIGN KEY (run_id) REFERENCES aqp_run(run_id),
    UNIQUE (run_id, position_no),
    INDEX (status, started_at)
);
