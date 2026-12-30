package com.ai.aqp.mapper;

import com.ai.aqp.entity.SuiteSnapshotEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/** 将固定题集实体映射到aqp_suite_snapshot表，供题集仓储读写。 */
@Mapper
public interface SuiteSnapshotMapper extends BaseMapper<SuiteSnapshotEntity> {
}
