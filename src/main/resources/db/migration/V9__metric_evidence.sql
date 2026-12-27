-- 判定事实与试次同事务写入 aqp_trial.result.assessment，按批次封存可重建的检索索引。
CREATE TABLE aqp_metric_definition (
    metric_id CHAR(3) NOT NULL, version VARCHAR(32) NOT NULL,
    label VARCHAR(100) NOT NULL, unit VARCHAR(32) NOT NULL, direction VARCHAR(8) NOT NULL,
    PRIMARY KEY(metric_id,version)
);
CREATE TABLE aqp_metric_snapshot (
    run_id CHAR(36) NOT NULL, version VARCHAR(32) NOT NULL, plan_digest CHAR(64) NOT NULL,
    indicators JSON NOT NULL, sealed_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY(run_id,version)
);
CREATE TABLE aqp_metric_observation (
    run_id CHAR(36) NOT NULL, version VARCHAR(32) NOT NULL, trial_id CHAR(36) NOT NULL,
    evidence JSON NOT NULL, PRIMARY KEY(run_id,version,trial_id)
);
CREATE TABLE aqp_comparison_pair (
    baseline CHAR(36) NOT NULL, candidate CHAR(36) NOT NULL, version VARCHAR(32) NOT NULL,
    pairs JSON NOT NULL, PRIMARY KEY(baseline,candidate,version)
);
