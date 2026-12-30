package com.ai.aqp.mapper;

import com.ai.aqp.entity.EvaluationTrial;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/** 将评测试次实体映射到aqp_trial表，供执行队列读写。 */
@Mapper
public interface EvaluationTrialMapper extends BaseMapper<EvaluationTrial> {
}
