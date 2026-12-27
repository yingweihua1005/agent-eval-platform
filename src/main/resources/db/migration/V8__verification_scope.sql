-- 固定建单时的判据与关联项。旧单无法证明当时的关联版本，需保守处理。
ALTER TABLE aqp_issue ADD COLUMN original_items JSON NULL;
ALTER TABLE aqp_issue_run ADD COLUMN actor VARCHAR(40) NULL,
    ADD COLUMN source_trial CHAR(36) NULL,
    ADD CONSTRAINT fk_issue_source_trial FOREIGN KEY(source_trial) REFERENCES aqp_trial(trial_id);
-- 原版与修订分开。历史单只在能还原单一原题时补录，不推测缺失的关联题。
UPDATE aqp_issue i JOIN aqp_trial t ON t.trial_id=i.origin_trial
SET i.original_items=JSON_ARRAY(t.spec)
WHERE JSON_LENGTH(i.required_items)=1 AND t.spec->>'$.caseId' IS NOT NULL;
