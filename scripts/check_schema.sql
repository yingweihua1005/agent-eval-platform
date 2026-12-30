-- 在评测控制库执行。仅检查项目维护的表，排除 Flyway 自管的迁移记录。
-- V17 基线为 45 张表、342 列。第一组结果核实库名和范围，后两组应为空。
SELECT DATABASE() AS schema_name, COUNT(DISTINCT t.table_name) AS project_tables,
       COUNT(c.column_name) AS project_columns
FROM information_schema.tables t
JOIN information_schema.columns c USING (table_schema,table_name)
WHERE t.table_schema = DATABASE() AND t.table_type = 'BASE TABLE' AND t.table_name REGEXP '^aqp_';

-- 独立唯一索引或单列主键才能保证 id 本身唯一，复合键的一部分不满足要求。
SELECT t.table_name, t.table_comment, c.ordinal_position, c.column_type, c.extra
FROM information_schema.tables t
LEFT JOIN information_schema.columns c
    ON c.table_schema=t.table_schema AND c.table_name=t.table_name AND c.column_name='id'
WHERE t.table_schema=DATABASE() AND t.table_type='BASE TABLE' AND t.table_name REGEXP '^aqp_'
  AND (t.table_comment NOT REGEXP '[一-龥]' OR c.column_name IS NULL OR c.ordinal_position <> 1
       OR c.is_nullable <> 'NO'
       OR c.extra NOT LIKE '%auto_increment%' OR c.data_type NOT IN ('bigint','int','mediumint','smallint','tinyint')
       OR NOT EXISTS (
           SELECT 1 FROM information_schema.statistics s
           WHERE s.table_schema=t.table_schema AND s.table_name=t.table_name AND s.non_unique=0
           GROUP BY s.index_name HAVING COUNT(*)=1 AND MAX(s.column_name)='id'
       ));

-- 返回缺中文说明的具体列，便于定位遗漏的新增字段。
SELECT c.table_name, c.column_name, c.column_comment
FROM information_schema.columns c
JOIN information_schema.tables t USING (table_schema,table_name)
WHERE c.table_schema=DATABASE() AND t.table_type='BASE TABLE' AND c.table_name REGEXP '^aqp_'
  AND c.column_comment NOT REGEXP '[一-龥]'
ORDER BY c.table_name,c.ordinal_position;
