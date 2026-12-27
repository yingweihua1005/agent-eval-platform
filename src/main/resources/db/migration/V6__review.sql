-- 不回填历史耗时。只有新写入的完成时间才能用于端到端延迟。
ALTER TABLE aqp_trial ADD COLUMN completed_at TIMESTAMP(3) NULL;
CREATE TABLE aqp_report_review (
    run_id CHAR(36) PRIMARY KEY,
    digest CHAR(64) NOT NULL,
    actor VARCHAR(40) NOT NULL,
    decision VARCHAR(16) NOT NULL,
    reason VARCHAR(512) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    FOREIGN KEY(run_id) REFERENCES aqp_run(run_id)
);
