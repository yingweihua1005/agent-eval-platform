-- V18 由在研调度变更预留。合并上线时需按版本顺序迁移。
ALTER TABLE aqp_execution_attempt
 ADD COLUMN execution_deadline DATETIME(3) NULL COMMENT '客服首次领取截止，不因接管延长，旧协议为空',
 ADD COLUMN recovery_deadline DATETIME(3) NULL COMMENT '一次只读核账的截止时间',
 ADD COLUMN recovery_count INT NOT NULL DEFAULT 0 COMMENT '客服核账窗口开启次数，最多一次',
 ADD COLUMN owner_version BIGINT NOT NULL DEFAULT 0 COMMENT '领取凭证代次',
 ADD COLUMN lease_until DATETIME(3) NULL COMMENT '客服执行持有者租约截止',
 ADD COLUMN source_digest CHAR(64) NULL COMMENT '行为裁判原始回执摘要',
 ADD COLUMN projection_digest CHAR(64) NULL COMMENT '实际问答及金标投影摘要',
 ADD COLUMN projection_policy VARCHAR(64) NULL COMMENT '外发字段策略版本',
 ADD COLUMN proof_until DATETIME(3) NULL COMMENT '签名材料绝对失效时间，UTC',
 ADD INDEX idx_eval_proof(proof_until,id),
 ADD INDEX idx_eval_lease(finished_at,lease_until,id);

ALTER TABLE aqp_run
 ADD COLUMN eval_check_at DATETIME(3) NULL COMMENT '客服待调度批次下次巡检时间',
 ADD COLUMN eval_blocked_at DATETIME(3) NULL COMMENT '本轮队首首次发现阻塞的时间',
 ADD COLUMN eval_block_reason VARCHAR(40) NULL COMMENT '目标或版本不可用原因，正常为空',
 ADD INDEX idx_eval_check(status,eval_check_at,id);
