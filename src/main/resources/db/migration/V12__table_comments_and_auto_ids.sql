-- 升级前排空执行队列并停止旧版服务。沿用原业务主键和外键，自增行号只在表内使用。
-- 原自增序号直接改名，保留已有值。业务 UUID 改用专名，对外仍按 UUID 传递。
ALTER TABLE aqp_case_revision
    COMMENT = '用例修订历史，每行保存一道题的一个不可变版本',
    MODIFY COLUMN case_id CHAR(36) NOT NULL COMMENT '用例业务编号，各次修订共用',
    MODIFY COLUMN intent_key CHAR(36) NOT NULL COMMENT '保存请求的幂等编号，重试沿用原值',
    MODIFY COLUMN revision INT NOT NULL COMMENT '同一用例下的修订号',
    MODIFY COLUMN spec JSON NOT NULL COMMENT '题面、断言及可选金标与上下文的完整快照',
    MODIFY COLUMN created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '本次修订保存时间',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_collection
    COMMENT = '评测集合，每行维护一个可编辑的集合草稿',
    CHANGE COLUMN id collection_id CHAR(36) NOT NULL COMMENT '集合业务编号，供冻结版本关联',
    MODIFY COLUMN kind VARCHAR(16) NOT NULL COMMENT '集合类别，DATA 评测、GOLD 金标、REGRESSION 回归',
    MODIFY COLUMN title VARCHAR(80) NOT NULL COMMENT '集合名称',
    MODIFY COLUMN draft JSON NOT NULL COMMENT '草稿成员的用例编号与修订号列表',
    MODIFY COLUMN generation INT NOT NULL DEFAULT 1 COMMENT '草稿并发控制版本，更新或发布时递增',
    MODIFY COLUMN created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '集合创建时间',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_comparison_pair
    COMMENT = '批次对比归档，每行对应一对有序批次和指标版本',
    MODIFY COLUMN baseline CHAR(36) NOT NULL COMMENT '基线批次编号',
    MODIFY COLUMN candidate CHAR(36) NOT NULL COMMENT '候选批次编号',
    MODIFY COLUMN version VARCHAR(32) NOT NULL COMMENT '配对结果所用指标版本',
    MODIFY COLUMN pairs JSON NOT NULL COMMENT '按原始试次位置对齐的判定变化与不可比原因列表',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_decision
    COMMENT = '用例审核流水，每行记录一次状态变更',
    CHANGE COLUMN event_no id BIGINT NOT NULL AUTO_INCREMENT COMMENT '自增审核事件序号，沿用历史事件编号',
    MODIFY COLUMN case_id CHAR(36) NOT NULL COMMENT '受审用例编号',
    MODIFY COLUMN revision INT NOT NULL COMMENT '受审修订号',
    MODIFY COLUMN state VARCHAR(16) NOT NULL COMMENT '操作后的审核状态',
    MODIFY COLUMN actor VARCHAR(40) NOT NULL COMMENT '执行本次操作的账号',
    MODIFY COLUMN remark VARCHAR(1024) NOT NULL COMMENT '本次操作说明或审核意见',
    MODIFY COLUMN created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '本次操作时间';

ALTER TABLE aqp_duel
    COMMENT = '双版本评测任务，每行关联同题运行的两个批次',
    CHANGE COLUMN id duel_id CHAR(36) NOT NULL COMMENT '对比任务业务编号，兼作提交幂等键',
    MODIFY COLUMN title VARCHAR(100) NOT NULL COMMENT '对比任务标题',
    MODIFY COLUMN baseline CHAR(36) NOT NULL COMMENT '基线端冻结版本编号',
    MODIFY COLUMN candidate CHAR(36) NOT NULL COMMENT '候选端冻结版本编号',
    MODIFY COLUMN base_run CHAR(36) NOT NULL COMMENT '基线端执行批次编号',
    MODIFY COLUMN next_run CHAR(36) NOT NULL COMMENT '候选端执行批次编号',
    MODIFY COLUMN plan_digest CHAR(64) NOT NULL COMMENT '预检确认的双版本计划摘要',
    MODIFY COLUMN definition JSON NOT NULL COMMENT '对比请求快照，包含范围、重复策略与版本选择',
    MODIFY COLUMN actor VARCHAR(64) NOT NULL COMMENT '提交对比的账号',
    MODIFY COLUMN created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '对比任务创建时间',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_eval_target
    COMMENT = '被测目标登记，每行绑定一个授权的本机端口',
    CHANGE COLUMN id target_id CHAR(36) NOT NULL COMMENT '目标业务编号，供冻结的部署版本引用',
    MODIFY COLUMN name VARCHAR(80) NOT NULL COMMENT '当前目标名称',
    MODIFY COLUMN port INT NOT NULL COMMENT '目标服务的本机 HTTP 端口',
    MODIFY COLUMN enabled BOOLEAN NOT NULL DEFAULT 1 COMMENT '是否允许使用此目标，停用保留历史',
    MODIFY COLUMN generation INT NOT NULL DEFAULT 1 COMMENT '目标编辑的并发控制版本',
    MODIFY COLUMN actor VARCHAR(64) NOT NULL COMMENT '最后登记或修改目标的账号',
    MODIFY COLUMN created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '首次登记时间',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_experiment
    COMMENT = '检索分流实验，每个策略版本对应一份观察方案',
    MODIFY COLUMN version BIGINT NOT NULL COMMENT '实际启用的抽样与分流策略版本',
    MODIFY COLUMN title VARCHAR(100) NOT NULL COMMENT '实验名称',
    MODIFY COLUMN metric VARCHAR(20) NOT NULL COMMENT '主要观察指标，CSAT 满意度、SOLVED 解决率、BAD 差评率',
    MODIFY COLUMN minimum INT NOT NULL COMMENT '每组所需最少有效反馈数',
    MODIFY COLUMN days INT NOT NULL COMMENT '从策略创建时间起计算的观察天数',
    MODIFY COLUMN hypothesis VARCHAR(500) NOT NULL COMMENT '实验拟验证的业务假设',
    MODIFY COLUMN actor VARCHAR(40) NOT NULL COMMENT '发起实验的账号',
    MODIFY COLUMN created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '观察方案登记时间',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_gate
    COMMENT = '项目全量回归控制，每库保留一行用于串行变更和候选登记',
    MODIFY COLUMN id INT NOT NULL AUTO_INCREMENT COMMENT '自增行号，固定使用第 1 行作为项目锁',
    MODIFY COLUMN candidate CHAR(36) NULL COMMENT '候选全量回归批次编号，空表示尚无候选或已失效';

ALTER TABLE aqp_handoff
    COMMENT = '人工接管样本，每行保存一条脱敏的已结束接管问答',
    CHANGE COLUMN id handoff_id CHAR(36) NOT NULL COMMENT '接管样本业务编号，供人工质检引用',
    MODIFY COLUMN alias_code VARCHAR(64) NOT NULL COMMENT '脱敏工单别名，用于去重',
    MODIFY COLUMN question VARCHAR(2000) NOT NULL COMMENT '脱敏后的用户提问',
    MODIFY COLUMN answer VARCHAR(4000) NOT NULL COMMENT '人工接管后的脱敏答复',
    MODIFY COLUMN actor VARCHAR(40) NOT NULL COMMENT '提交样本的评测员账号',
    MODIFY COLUMN created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '平台录入时间',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_import_line
    COMMENT = '用例导入去重记录，每行对应一次成功新增的源数据行',
    MODIFY COLUMN source_key CHAR(64) NOT NULL COMMENT '用于识别重复导入的来源摘要',
    MODIFY COLUMN content_hash CHAR(64) NOT NULL COMMENT '导入用例内容摘要，用于检测同源内容变化',
    MODIFY COLUMN batch_id CHAR(36) NOT NULL COMMENT '本次导入批号',
    MODIFY COLUMN case_id CHAR(36) NOT NULL COMMENT '导入时创建的用例编号',
    MODIFY COLUMN line_no INT NOT NULL COMMENT '源数据中该条记录的行号',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_incident
    COMMENT = '问题失败记录，每行关联一张问题单与一次实际失败',
    MODIFY COLUMN issue_id CHAR(36) NOT NULL COMMENT '关联的问题业务编号',
    MODIFY COLUMN trial_id CHAR(36) NOT NULL COMMENT '产生失败证据的试次编号',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_inspection
    COMMENT = '独立人工质检，每个来源样本仅保留一次判定',
    MODIFY COLUMN kind VARCHAR(12) NOT NULL COMMENT '样本来源，TRIAL 离线、ONLINE 在线、HANDOFF 人工接管',
    MODIFY COLUMN source_id CHAR(36) NOT NULL COMMENT '对应试次、线上轮次或接管样本的业务编号',
    MODIFY COLUMN decision VARCHAR(12) NOT NULL COMMENT '人工结论，PASS 通过、FAIL 失败、UNKNOWN 不可判',
    MODIFY COLUMN reason VARCHAR(1000) NOT NULL COMMENT '审核员给出的判定依据',
    MODIFY COLUMN actor VARCHAR(40) NOT NULL COMMENT '独立质检账号',
    MODIFY COLUMN created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '判定提交时间',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_issue
    COMMENT = '评测问题单，每行跟踪一个失败来源及其必测范围',
    CHANGE COLUMN id issue_id CHAR(36) NOT NULL COMMENT '问题业务编号，供失败记录和处理步骤引用',
    MODIFY COLUMN root_id CHAR(36) NOT NULL COMMENT '源试次链的根编号，用于同源问题去重',
    MODIFY COLUMN origin_trial CHAR(36) NOT NULL COMMENT '建单所依据的实际试次编号',
    MODIFY COLUMN owner_name VARCHAR(80) NOT NULL COMMENT '问题责任人',
    MODIFY COLUMN cause VARCHAR(512) NOT NULL COMMENT '人工确认的失败原因',
    MODIFY COLUMN required_items JSON NOT NULL COMMENT '当前复验必须覆盖的用例修订与判据快照列表',
    MODIFY COLUMN created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '问题建单时间',
    MODIFY COLUMN pending VARCHAR(16) NULL COMMENT '待处理标记，RELAPSE 复发、RECHECK 需重验，空表示无额外标记',
    MODIFY COLUMN source_id CHAR(36) NULL COMMENT '质检转正来源编号，普通失败建单时为空',
    MODIFY COLUMN original_items JSON NULL COMMENT '建单时的原始必测项，历史范围无法还原时为空',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_issue_run
    COMMENT = '问题处理步骤，每行绑定一次复验、纠错或全量回归',
    MODIFY COLUMN run_id CHAR(36) NOT NULL COMMENT '本步骤执行的评测批次编号',
    MODIFY COLUMN issue_id CHAR(36) NOT NULL COMMENT '关联的问题业务编号',
    MODIFY COLUMN phase VARCHAR(16) NOT NULL COMMENT '处理阶段，VERIFY 修复复验、RULE 判据纠错、FULL 全量回归',
    CHANGE COLUMN seq id BIGINT NOT NULL AUTO_INCREMENT COMMENT '自增步骤序号，沿用历史顺序并用于并发校验',
    MODIFY COLUMN fix_ref VARCHAR(256) NOT NULL COMMENT '修复说明或相应验证依据',
    MODIFY COLUMN actor VARCHAR(40) NULL COMMENT '发起步骤的账号，历史记录可为空',
    MODIFY COLUMN source_trial CHAR(36) NULL COMMENT '本次复验依据的原试次编号，未指定时为空';

ALTER TABLE aqp_lineage
    COMMENT = '试次来源链，每行记录一次执行的复测关系和重复位置',
    MODIFY COLUMN trial_id CHAR(36) NOT NULL COMMENT '当前试次编号',
    MODIFY COLUMN root_id CHAR(36) NOT NULL COMMENT '首次执行的根试次编号，初跑指向自身',
    MODIFY COLUMN parent_trial CHAR(36) NULL COMMENT '直接来源试次编号，初跑为空',
    MODIFY COLUMN repeat_no INT NOT NULL COMMENT '同题第几次执行，从 1 开始，复测继承原序号',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_metric_definition
    COMMENT = '指标字典，每行定义一个版本下的一项评测指标',
    MODIFY COLUMN metric_id CHAR(3) NOT NULL COMMENT '指标代码，如 M01',
    MODIFY COLUMN version VARCHAR(32) NOT NULL COMMENT '指标计算口径版本',
    MODIFY COLUMN label VARCHAR(100) NOT NULL COMMENT '报告展示的指标名称',
    MODIFY COLUMN unit VARCHAR(32) NOT NULL COMMENT '指标结果的计量单位',
    MODIFY COLUMN direction VARCHAR(8) NOT NULL COMMENT '阈值方向，MIN 为下限、MAX 为上限',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_metric_observation
    COMMENT = '试次指标证据，每行保存一个口径下的单次判分事实',
    MODIFY COLUMN run_id CHAR(36) NOT NULL COMMENT '所属评测批次编号',
    MODIFY COLUMN version VARCHAR(32) NOT NULL COMMENT '指标计算口径版本',
    MODIFY COLUMN trial_id CHAR(36) NOT NULL COMMENT '产生证据的试次编号',
    MODIFY COLUMN evidence JSON NOT NULL COMMENT '分层判定及指标分子分母，JSON 空值表示无判分事实',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_metric_snapshot
    COMMENT = '批次指标归档，每行保存一个已结束批次在指定口径下的汇总',
    MODIFY COLUMN run_id CHAR(36) NOT NULL COMMENT '已结束的评测批次编号',
    MODIFY COLUMN version VARCHAR(32) NOT NULL COMMENT '指标计算口径版本',
    MODIFY COLUMN plan_digest CHAR(64) NOT NULL COMMENT '原批次执行计划摘要',
    MODIFY COLUMN indicators JSON NOT NULL COMMENT '指标结果、样本范围及排除项列表',
    MODIFY COLUMN sealed_at TIMESTAMP(3) NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '本版汇总封存时间',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_policy
    COMMENT = '线上质检策略历史，每行保存一版抽样与检索配置',
    MODIFY COLUMN version BIGINT NOT NULL COMMENT '策略版本号，0 为初始策略',
    MODIFY COLUMN config JSON NOT NULL COMMENT '抽样比例、分流设置及各组检索参数快照',
    MODIFY COLUMN created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '策略保存时间',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_promotion
    COMMENT = '质检问题转为用例的记录，每行绑定原始样本与首次验证',
    MODIFY COLUMN source_id CHAR(36) NOT NULL COMMENT '原始在线轮次或离线试次编号',
    MODIFY COLUMN origin VARCHAR(12) NOT NULL COMMENT '来源类别，online 在线轮次、trial 离线试次',
    MODIFY COLUMN cause VARCHAR(32) NOT NULL COMMENT '人工确认的根因类别',
    MODIFY COLUMN reason VARCHAR(1000) NOT NULL COMMENT '根因判定依据',
    MODIFY COLUMN question_key CHAR(64) NOT NULL COMMENT '用于避免重复转入的问题摘要',
    MODIFY COLUMN case_id CHAR(36) NOT NULL COMMENT '转入题库生成的用例编号',
    MODIFY COLUMN run_id CHAR(36) NOT NULL COMMENT '首次验证批次编号',
    MODIFY COLUMN created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '转入时间',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_protected
    COMMENT = '项目回归保护范围，每行保存一个必须覆盖的用例修订',
    MODIFY COLUMN case_id CHAR(36) NOT NULL COMMENT '纳入保护的用例编号',
    MODIFY COLUMN revision INT NOT NULL COMMENT '全量回归须覆盖的修订号',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_regrade
    COMMENT = '试次重判历史，每行保留一次独立重判，不覆盖原判',
    CHANGE COLUMN seq id BIGINT NOT NULL AUTO_INCREMENT COMMENT '自增重判序号，沿用历史重判顺序',
    MODIFY COLUMN trial_id CHAR(36) NOT NULL COMMENT '被重新判分的原试次编号',
    MODIFY COLUMN intent_key CHAR(36) NOT NULL COMMENT '重判请求幂等编号',
    MODIFY COLUMN actor VARCHAR(40) NOT NULL COMMENT '发起重判的账号',
    MODIFY COLUMN result JSON NOT NULL COMMENT '本次重判结论、裁判意见与证据快照',
    MODIFY COLUMN created_at TIMESTAMP(3) NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '重判记录生成时间';

ALTER TABLE aqp_replacement
    COMMENT = '判据修订替换历史，每行记录同一用例的一次新旧版本替换',
    MODIFY COLUMN case_id CHAR(36) NOT NULL COMMENT '发生替换的用例编号',
    MODIFY COLUMN old_rev INT NOT NULL COMMENT '被替代的旧修订号',
    MODIFY COLUMN new_rev INT NOT NULL COMMENT '接替原判据的新修订号',
    MODIFY COLUMN actor VARCHAR(40) NOT NULL COMMENT '执行替换的账号',
    MODIFY COLUMN reason VARCHAR(512) NOT NULL COMMENT '替换原判据的理由',
    MODIFY COLUMN created_at TIMESTAMP(3) NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '替换登记时间',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_report_review
    COMMENT = '评测报告复核，每个批次保留一份独立复核意见',
    MODIFY COLUMN run_id CHAR(36) NOT NULL COMMENT '被复核的评测批次编号',
    MODIFY COLUMN digest CHAR(64) NOT NULL COMMENT '复核时绑定的批次执行计划摘要',
    MODIFY COLUMN actor VARCHAR(40) NOT NULL COMMENT '执行报告复核的账号',
    MODIFY COLUMN decision VARCHAR(16) NOT NULL COMMENT '人工复核决定',
    MODIFY COLUMN reason VARCHAR(512) NOT NULL COMMENT '复核依据和意见',
    MODIFY COLUMN created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '复核提交时间',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_run
    COMMENT = '离线评测批次，每行对应一次提交的执行计划',
    MODIFY COLUMN run_id CHAR(36) NOT NULL COMMENT '批次业务编号，供试次与报告引用',
    MODIFY COLUMN intent_key CHAR(36) NOT NULL COMMENT '提交幂等编号，相同请求重试复用',
    MODIFY COLUMN plan_digest CHAR(64) NOT NULL COMMENT '预检确认的执行计划摘要',
    MODIFY COLUMN plan JSON NOT NULL COMMENT '执行计划快照，含目标、题目、判分版本和重复策略',
    MODIFY COLUMN parent_id CHAR(36) NULL COMMENT '来源批次编号，独立初跑为空',
    MODIFY COLUMN status VARCHAR(16) NOT NULL COMMENT '批次调度状态，区分排队、执行、取消中和终态',
    MODIFY COLUMN created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '批次提交时间',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_sample
    COMMENT = '在线质检样本，每行记录一个授权轮次的曝光或抽检结果',
    MODIFY COLUMN turn_id CHAR(36) NOT NULL COMMENT '被测端问答轮次编号，用于同步去重',
    MODIFY COLUMN seq_no BIGINT NOT NULL COMMENT '被测端样本流水序号',
    MODIFY COLUMN version BIGINT NOT NULL COMMENT '轮次使用的抽样策略版本',
    MODIFY COLUMN arm VARCHAR(12) NOT NULL COMMENT '实际分配的检索实验组别',
    MODIFY COLUMN retrieved BOOLEAN NOT NULL COMMENT '本轮是否发生知识检索',
    MODIFY COLUMN elapsed BIGINT NOT NULL COMMENT '本轮响应耗时，单位毫秒',
    MODIFY COLUMN payload JSON NOT NULL COMMENT '同步的轮次指标及获准采集的问答快照',
    MODIFY COLUMN rating INT NULL COMMENT '用户满意度评分，未评分为空',
    MODIFY COLUMN resolved BOOLEAN NULL COMMENT '用户反馈问题是否解决，未反馈为空',
    MODIFY COLUMN status VARCHAR(16) NOT NULL COMMENT '质检执行状态或判定结论，METRIC 仅用于统计',
    MODIFY COLUMN review JSON NULL COMMENT '模型质检结果和判定依据，尚无结果时为空',
    MODIFY COLUMN started_at TIMESTAMP(3) NULL COMMENT '裁判领取任务时间，未领取时为空',
    MODIFY COLUMN created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '控制端接收样本的时间',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_standard
    COMMENT = '用例审核状态，每行维护一个修订当前的金标审核信息',
    MODIFY COLUMN case_id CHAR(36) NOT NULL COMMENT '送审用例编号',
    MODIFY COLUMN revision INT NOT NULL COMMENT '对应的用例修订号',
    MODIFY COLUMN author VARCHAR(40) NOT NULL COMMENT '创建该修订的账号',
    MODIFY COLUMN basis VARCHAR(512) NOT NULL COMMENT '制定判据时使用的业务依据',
    MODIFY COLUMN state VARCHAR(16) NOT NULL COMMENT '当前审核状态，如草稿、待审、通过、退回或失效',
    MODIFY COLUMN actor VARCHAR(40) NOT NULL COMMENT '最近一次操作账号',
    MODIFY COLUMN opinion VARCHAR(512) NOT NULL DEFAULT '' COMMENT '最近审核意见，空串表示无意见',
    MODIFY COLUMN updated_at TIMESTAMP(3) NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '审核信息最近更新时间',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_suite_snapshot
    COMMENT = '固定题集快照，每行保存一份可重复执行的题目清单',
    MODIFY COLUMN snapshot_id CHAR(36) NOT NULL COMMENT '题集快照业务编号',
    MODIFY COLUMN title VARCHAR(80) NOT NULL COMMENT '冻结时的题集名称',
    MODIFY COLUMN items JSON NOT NULL COMMENT '按执行顺序保存的用例编号、修订和题目内容列表',
    MODIFY COLUMN created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '快照创建时间',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_target_version
    COMMENT = '被测部署冻结版本，每行保存一次经核验的部署清单',
    CHANGE COLUMN id version_id CHAR(36) NOT NULL COMMENT '冻结部署的业务版本编号',
    MODIFY COLUMN target_id CHAR(36) NOT NULL COMMENT '来源评测目标编号',
    MODIFY COLUMN target_name VARCHAR(80) NOT NULL COMMENT '冻结时的目标名称',
    MODIFY COLUMN port INT NOT NULL COMMENT '冻结时的本机服务端口',
    MODIFY COLUMN label VARCHAR(80) NOT NULL COMMENT '同一目标下唯一的版本标签',
    MODIFY COLUMN note VARCHAR(500) NOT NULL COMMENT '版本变更说明',
    MODIFY COLUMN manifest LONGTEXT NOT NULL COMMENT '验签所用部署清单原文，保留 JSON 字符顺序',
    MODIFY COLUMN actor VARCHAR(64) NOT NULL COMMENT '冻结版本的账号',
    MODIFY COLUMN created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '版本冻结时间',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_trial
    COMMENT = '评测试次，每行对应批次内一道题的一次独立执行',
    MODIFY COLUMN trial_id CHAR(36) NOT NULL COMMENT '试次业务编号，同时用作被测端请求编号',
    MODIFY COLUMN run_id CHAR(36) NOT NULL COMMENT '所属批次编号',
    MODIFY COLUMN position_no INT NOT NULL COMMENT '批次内展开后的执行位置，从 1 开始',
    MODIFY COLUMN spec JSON NOT NULL COMMENT '该试次的用例编号、修订和完整判据快照',
    MODIFY COLUMN status VARCHAR(16) NOT NULL COMMENT '试次调度状态，区别于结果内的判分结论',
    MODIFY COLUMN started_at TIMESTAMP(3) NULL COMMENT '领取任务的时间，未执行时为空',
    MODIFY COLUMN duration_ms BIGINT NULL COMMENT '提问、对账及判分总耗时，单位毫秒，未测得时为空',
    MODIFY COLUMN result JSON NULL COMMENT '回答、判定和执行证据快照，尚无结果时为空',
    MODIFY COLUMN completed_at TIMESTAMP(3) NULL COMMENT '执行结束时间，未完成或缺少历史记录时为空',
    MODIFY COLUMN part_no INT NOT NULL DEFAULT 1 COMMENT '批次内的分段号，从 1 开始',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;

ALTER TABLE aqp_verification
    COMMENT = '质检转正验证链，每行关联原始来源与一次验证批次',
    MODIFY COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '自增验证序号，按序定位最新验证',
    MODIFY COLUMN source_id CHAR(36) NOT NULL COMMENT '质检转正来源编号',
    MODIFY COLUMN run_id CHAR(36) NOT NULL COMMENT '首次验证或后续复测的批次编号';

ALTER TABLE aqp_version
    COMMENT = '集合发布记录，每行将一个集合版本映射到冻结的题集快照',
    MODIFY COLUMN snapshot_id CHAR(36) NOT NULL COMMENT '发布时保存的题集快照编号',
    MODIFY COLUMN collection_id CHAR(36) NOT NULL COMMENT '所属集合业务编号',
    MODIFY COLUMN version_no INT NOT NULL COMMENT '同一集合内递增的发布版本号',
    ADD COLUMN id BIGINT NOT NULL AUTO_INCREMENT COMMENT '表内自增行号' UNIQUE;
