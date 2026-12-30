# 评测控制库 V12 与 V13 升级

[Flyway V12](../src/main/resources/db/migration/V12__table_comments_and_auto_ids.sql) 为 32 张业务表和 218 个字段补充中文说明。Flyway 的版本历史表由框架维护。原业务主键、唯一性、外键和 API 编号不变，自增列只标识表内行。不能用新增的自增顺序推断历史事件的发生时间。

[Flyway V13](../src/main/resources/db/migration/V13__id_first.sql) 将 28 张表的自增 `id` 移到第一列，另 4 张表已符合要求。其他字段的相对顺序和原有编号保持不变。

## 部署顺序

1. 确认本机控制库名，暂停提交并排空队列。停止共用此库的所有旧评测实例，做好一致性备份并验证可恢复性。MySQL 逐表提交 DDL，部分表可能重建，预留窗口和磁盘空间。
2. 使用含 V11 工作台、V12 和 V13 迁移及配套 Java 变更的同一版本构建并启动一个评测实例，等待 Flyway 完成。不要单独执行迁移 SQL 或将旧服务连接到 V12。
3. 使用控制库连接执行 [只读检查](../scripts/check_schema.sql)。V13 应显示 32 张表、218 列，后两组结果都为空。若某张表的 `id` 不在第一列，第二组结果会标出实际列序号。对照备份检查业务编号、各表行数与历史报告，再恢复其他同版本实例。
4. 若中途失败，保持停写并检查实际完成的表。需要回退时先将升级前备份还原到独立空库，验证后与旧程序一同切换。不要清空原库或直接重跑已执行的 DDL。

## 旧查询适配

| 表 | 原列 | V12 列 |
|---|---|---|
| aqp_collection | id | collection_id |
| aqp_issue | id | issue_id |
| aqp_eval_target | id | target_id |
| aqp_target_version | id | version_id |
| aqp_duel | id | duel_id |
| aqp_handoff | id | handoff_id |
| aqp_decision | event_no | id |
| aqp_issue_run、aqp_regrade | seq | id |

原有自增值及其排序保留，问题处理、重判接口仍使用 seq。aqp_gate 保留第 1 行作为项目锁，aqp_verification 沿用原自增列。其余表新增自增列并建立单列唯一索引。

## 查看数据字典

在目标控制库中执行以下查询，可按表查看具体字段的业务含义。

```sql
SELECT t.table_name, t.table_comment, c.column_name, c.column_type, c.column_comment
FROM information_schema.tables t
JOIN information_schema.columns c USING (table_schema, table_name)
WHERE t.table_schema = DATABASE() AND t.table_type = 'BASE TABLE'
  AND t.table_name REGEXP '^aqp_'
ORDER BY t.table_name, c.ordinal_position;
```
