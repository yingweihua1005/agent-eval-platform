-- 历史用例仍可探索，不自动变为已审金标。
CREATE TABLE aqp_standard (
    case_id CHAR(36) NOT NULL, revision INT NOT NULL,
    author VARCHAR(40) NOT NULL, basis VARCHAR(512) NOT NULL,
    state VARCHAR(16) NOT NULL, actor VARCHAR(40) NOT NULL,
    opinion VARCHAR(512) NOT NULL DEFAULT '',
    updated_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY(case_id,revision),
    FOREIGN KEY(case_id,revision) REFERENCES aqp_case_revision(case_id,revision)
);
CREATE TABLE aqp_decision (
    event_no BIGINT AUTO_INCREMENT PRIMARY KEY,
    case_id CHAR(36) NOT NULL, revision INT NOT NULL, state VARCHAR(16) NOT NULL,
    actor VARCHAR(40) NOT NULL, remark VARCHAR(1024) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    FOREIGN KEY(case_id,revision) REFERENCES aqp_standard(case_id,revision)
);
CREATE TABLE aqp_import_line (
    source_key CHAR(64) PRIMARY KEY, content_hash CHAR(64) NOT NULL,
    batch_id CHAR(36) NOT NULL, case_id CHAR(36) NOT NULL,
    line_no INT NOT NULL, INDEX(batch_id)
);
CREATE TABLE aqp_collection (
    id CHAR(36) PRIMARY KEY, kind VARCHAR(16) NOT NULL, title VARCHAR(80) NOT NULL,
    draft JSON NOT NULL, generation INT NOT NULL DEFAULT 1,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);
CREATE TABLE aqp_version (
    snapshot_id CHAR(36) PRIMARY KEY, collection_id CHAR(36) NOT NULL, version_no INT NOT NULL,
    UNIQUE(collection_id,version_no),
    FOREIGN KEY(collection_id) REFERENCES aqp_collection(id),
    FOREIGN KEY(snapshot_id) REFERENCES aqp_suite_snapshot(snapshot_id)
);
-- 重复序号从原计划继承。复测本次位置、父试次和初始试次分别保存。
CREATE TABLE aqp_lineage (
    trial_id CHAR(36) PRIMARY KEY, root_id CHAR(36) NOT NULL, parent_trial CHAR(36),
    repeat_no INT NOT NULL, INDEX(root_id),
    FOREIGN KEY(trial_id) REFERENCES aqp_trial(trial_id)
);
CREATE TABLE aqp_issue (
    id CHAR(36) PRIMARY KEY, root_id CHAR(36) NOT NULL UNIQUE, origin_trial CHAR(36) NOT NULL,
    owner_name VARCHAR(80) NOT NULL, cause VARCHAR(512) NOT NULL,
    required_items JSON NOT NULL, created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    FOREIGN KEY(origin_trial) REFERENCES aqp_trial(trial_id)
);
CREATE TABLE aqp_issue_run (
    run_id CHAR(36) PRIMARY KEY, issue_id CHAR(36) NOT NULL, phase VARCHAR(16) NOT NULL,
    seq BIGINT NOT NULL AUTO_INCREMENT UNIQUE, fix_ref VARCHAR(256) NOT NULL,
    FOREIGN KEY(issue_id) REFERENCES aqp_issue(id), FOREIGN KEY(run_id) REFERENCES aqp_run(run_id),
    INDEX(issue_id,seq)
);
