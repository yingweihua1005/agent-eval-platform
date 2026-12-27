-- 旧批次与题库 JSON 向后兼容。策略只追加，允许追溯生效时参数。
CREATE TABLE aqp_policy (
    version BIGINT PRIMARY KEY,
    config JSON NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);
INSERT INTO aqp_policy(version,config) VALUES (0,
'{"version":0,"sample":0,"enabled":false,"ratio":50,"salt":"control-1","baseline":null,
"a":{"topK":3,"candidates":10,"hybrid":true,"rerankerEnabled":true,"minScore":0.08,"relativeScoreRatio":0,"coarseMinScore":3},
"b":{"topK":5,"candidates":15,"hybrid":true,"rerankerEnabled":true,"minScore":0.08,"relativeScoreRatio":0,"coarseMinScore":3}}');

CREATE TABLE aqp_sample (
    turn_id CHAR(36) PRIMARY KEY,
    seq_no BIGINT NOT NULL,
    version BIGINT NOT NULL,
    arm VARCHAR(12) NOT NULL,
    retrieved BOOLEAN NOT NULL,
    elapsed BIGINT NOT NULL,
    payload JSON NOT NULL,
    rating INT,
    resolved BOOLEAN,
    status VARCHAR(16) NOT NULL,
    review JSON,
    started_at TIMESTAMP(3),
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX (version,arm,retrieved),
    INDEX (status,created_at),
    FOREIGN KEY(version) REFERENCES aqp_policy(version)
);

-- 反馈来源和人工确认的根因不可丢，重复操作不重复发起问答。
CREATE TABLE aqp_promotion (
    source_id CHAR(36) PRIMARY KEY,
    origin VARCHAR(12) NOT NULL,
    cause VARCHAR(32) NOT NULL,
    reason VARCHAR(1000) NOT NULL,
    question_key CHAR(64) NOT NULL UNIQUE,
    case_id CHAR(36) NOT NULL,
    run_id CHAR(36) NOT NULL UNIQUE,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    FOREIGN KEY(run_id) REFERENCES aqp_run(run_id)
);
