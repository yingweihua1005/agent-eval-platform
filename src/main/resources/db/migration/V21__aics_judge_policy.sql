CREATE TABLE aqp_aics_judge_policy (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '自增主键',
    version BIGINT NOT NULL COMMENT '客服裁判策略版本号',
    config JSON NOT NULL COMMENT '冻结的提示词、模型和计分维度，不包含连接凭据',
    actor VARCHAR(64) NOT NULL COMMENT '发布操作者',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '发布时间',
    UNIQUE KEY uk_aics_judge_version(version)
) COMMENT='客服单轮评测裁判策略历史';
