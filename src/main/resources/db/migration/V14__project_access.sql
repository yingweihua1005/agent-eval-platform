-- 原有业务数据全部归属当前控制库。项目编号用于授权，绝不按请求参数切换数据源。
CREATE TABLE aqp_project (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '项目自增行号',
    project_key CHAR(36) NOT NULL UNIQUE COMMENT '项目对外编号，初始化后不可修改',
    name VARCHAR(80) NOT NULL COMMENT '项目名称',
    description VARCHAR(300) NOT NULL DEFAULT '' COMMENT '项目用途及数据范围',
    revision BIGINT NOT NULL DEFAULT 1 COMMENT '编辑版本，防止覆盖他人修改',
    singleton TINYINT NOT NULL DEFAULT 1 UNIQUE COMMENT '控制库固定单项目，禁止登记第二行',
    CONSTRAINT ck_aqp_one_project CHECK (singleton = 1 AND revision > 0)
) COMMENT='本控制库绑定的项目，每库只登记一个项目';
INSERT INTO aqp_project(project_key,name) VALUES(UUID(),DATABASE());

CREATE TABLE aqp_user (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '用户自增行号',
    username VARCHAR(40) NOT NULL UNIQUE COMMENT '不可变登录标识，停用后不复用',
    display_name VARCHAR(60) NOT NULL COMMENT '显示名称',
    password_hash VARCHAR(180) NULL COMMENT '个人密码的加盐散列，部署账号使用环境凭据时为空',
    enabled BOOLEAN NOT NULL DEFAULT TRUE COMMENT '是否允许登录',
    revision BIGINT NOT NULL DEFAULT 1 COMMENT '凭据或权限变化时递增，使旧会话失效',
    last_login DATETIME(3) NULL COMMENT '最近一次网页登录时间，未登录为空',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '账号创建时间'
) COMMENT='工作台身份，每个登录标识一行';
CREATE TABLE aqp_project_member (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '授权自增行号',
    project_id BIGINT NOT NULL COMMENT '所属控制库项目行号',
    user_id BIGINT NOT NULL COMMENT '被授权用户行号',
    role_code VARCHAR(16) NOT NULL COMMENT '项目角色 admin、evaluator、reviewer 或 viewer',
    UNIQUE KEY uq_project_user(project_id,user_id),
    FOREIGN KEY(project_id) REFERENCES aqp_project(id),
    FOREIGN KEY(user_id) REFERENCES aqp_user(id),
    CHECK (role_code IN ('admin','evaluator','reviewer','viewer'))
) COMMENT='项目成员授权，每位成员在当前项目只承担一种角色';
INSERT INTO aqp_user(username,display_name) VALUES('evaluator','部署评测账号'),('reviewer','部署审核账号');
INSERT INTO aqp_project_member(project_id,user_id,role_code) SELECT p.id,u.id,u.username FROM aqp_user u CROSS JOIN aqp_project p;

CREATE TABLE aqp_operation_log (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY COMMENT '审计流水行号',
    actor VARCHAR(40) NOT NULL COMMENT '真实登录标识，未认证时为匿名',
    action VARCHAR(120) NOT NULL COMMENT '接口或配置变更类型',
    object_key VARCHAR(120) NOT NULL DEFAULT '' COMMENT '操作对象编号或操作请求编号，不含正文',
    status_code SMALLINT NOT NULL COMMENT '响应状态码，拒绝及异常也记录',
    summary VARCHAR(500) NOT NULL DEFAULT '' COMMENT '白名单字段的变更摘要或错误分类，不记录凭据和问答',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '服务端记录时间',
    INDEX ix_operation_actor(actor,created_at)
) COMMENT='工作台操作审计，每次认证、变更或拒绝一条';
ALTER TABLE aqp_eval_target
    ADD COLUMN environment_name VARCHAR(40) NOT NULL DEFAULT '测试' COMMENT '环境展示名称，不替代签名隔离域',
    ADD COLUMN timeout_seconds INT NOT NULL DEFAULT 90 COMMENT 'Agent 单次问答请求时限，单位秒';
ALTER TABLE aqp_case_revision ADD COLUMN created_by VARCHAR(40) NULL COMMENT '修订实际创建者，历史未记录时为空';
ALTER TABLE aqp_run ADD COLUMN created_by VARCHAR(40) NULL COMMENT '批次实际提交者，历史未记录时为空';
