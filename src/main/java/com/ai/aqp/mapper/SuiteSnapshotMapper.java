package com.ai.aqp.mapper;

import com.ai.aqp.entity.SuiteSnapshotEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/** aqp_suite_snapshot 的单表访问，状态流转由仓储显式加锁。 */
@Mapper
public interface SuiteSnapshotMapper extends BaseMapper<SuiteSnapshotEntity> {
}
