package com.ai.aqp.mapper;

import com.ai.aqp.entity.EvaluationRun;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/** 将评测批次实体映射到aqp_run表，供批次仓储读写。 */
@Mapper
public interface EvaluationRunMapper extends BaseMapper<EvaluationRun> {
}
