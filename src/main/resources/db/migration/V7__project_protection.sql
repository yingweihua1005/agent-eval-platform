-- 一个控制库对应一个项目。迁移后先继承所有已冻结的回归题，旧报告保留，但需重新全量验证。
CREATE TABLE aqp_gate (
    id INT PRIMARY KEY, candidate CHAR(36), FOREIGN KEY(candidate) REFERENCES aqp_run(run_id)
);
INSERT INTO aqp_gate(id) VALUES(1);
CREATE TABLE aqp_protected (
    case_id CHAR(36) PRIMARY KEY, revision INT NOT NULL,
    FOREIGN KEY(case_id,revision) REFERENCES aqp_case_revision(case_id,revision)
);
INSERT INTO aqp_protected(case_id,revision)
SELECT x.cid, MAX(x.rev) FROM aqp_version v JOIN aqp_collection c ON v.collection_id=c.id
JOIN aqp_suite_snapshot s USING(snapshot_id)
JOIN JSON_TABLE(s.items,'$[*]' COLUMNS(cid CHAR(36) PATH '$.caseId',rev INT PATH '$.revision')) x ON TRUE
WHERE c.kind='REGRESSION' GROUP BY x.cid;

ALTER TABLE aqp_issue ADD COLUMN pending VARCHAR(16), ADD COLUMN source_id CHAR(36) UNIQUE;
CREATE TABLE aqp_replacement (
    case_id CHAR(36) NOT NULL, old_rev INT NOT NULL, new_rev INT NOT NULL,
    actor VARCHAR(40) NOT NULL, reason VARCHAR(512) NOT NULL,
    created_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY(case_id,old_rev),
    FOREIGN KEY(case_id,old_rev) REFERENCES aqp_case_revision(case_id,revision),
    FOREIGN KEY(case_id,new_rev) REFERENCES aqp_case_revision(case_id,revision)
);
CREATE TABLE aqp_incident (
    issue_id CHAR(36) NOT NULL, trial_id CHAR(36) NOT NULL,
    PRIMARY KEY(issue_id,trial_id), INDEX(trial_id),
    FOREIGN KEY(issue_id) REFERENCES aqp_issue(id), FOREIGN KEY(trial_id) REFERENCES aqp_trial(trial_id)
);
CREATE TABLE aqp_regrade (
    seq BIGINT PRIMARY KEY AUTO_INCREMENT, trial_id CHAR(36) NOT NULL,
    intent_key CHAR(36) NOT NULL UNIQUE, actor VARCHAR(40) NOT NULL, result JSON NOT NULL,
    created_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3), INDEX(trial_id,seq),
    FOREIGN KEY(trial_id) REFERENCES aqp_trial(trial_id)
);
ALTER TABLE aqp_trial ADD COLUMN part_no INT NOT NULL DEFAULT 1;
-- 补齐旧质检转正记录的后续入口，首次验证结果仍须走独立审核，不转成已验证问题。
INSERT INTO aqp_issue(id,root_id,origin_trial,owner_name,cause,required_items,source_id)
SELECT UUID(), t.trial_id,t.trial_id,'质检组',LEFT(p.reason,512),JSON_ARRAY(t.spec),p.source_id
FROM aqp_promotion p JOIN aqp_trial t USING(run_id)
WHERE NOT EXISTS(SELECT 1 FROM aqp_issue i WHERE i.root_id=t.trial_id);
UPDATE aqp_issue i JOIN aqp_trial t ON t.trial_id=i.root_id JOIN aqp_promotion p ON p.run_id=t.run_id
SET i.source_id=p.source_id WHERE i.source_id IS NULL;

-- 旧库有原单和复验明细时保留已知失败。既有试次只补流水，不能把已处理的失败当成今天的复发。
INSERT INTO aqp_incident(issue_id,trial_id)
SELECT i.id,t.trial_id FROM aqp_issue i JOIN aqp_trial t ON t.trial_id=i.origin_trial
WHERE t.result->>'$.verdict'='FAIL'
UNION
SELECT x.issue_id,t.trial_id FROM aqp_issue_run x JOIN aqp_trial t USING(run_id)
WHERE x.phase='VERIFY' AND t.result->>'$.verdict'='FAIL';
