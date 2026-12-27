-- 每一次基于原金标的重跑保留来源。单独载入并改变标准的新题不会改变原问题的状态。
CREATE TABLE aqp_verification (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    source_id CHAR(36) NOT NULL,
    run_id CHAR(36) NOT NULL UNIQUE,
    INDEX (source_id,id),
    FOREIGN KEY (source_id) REFERENCES aqp_promotion(source_id),
    FOREIGN KEY (run_id) REFERENCES aqp_run(run_id)
);
INSERT INTO aqp_verification(source_id,run_id) SELECT source_id,run_id FROM aqp_promotion;
