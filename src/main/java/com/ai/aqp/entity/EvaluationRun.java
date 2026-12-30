package com.ai.aqp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/** 保存一次评测提交的冻结计划和批次执行状态。 */
@Getter
@Setter
@TableName("aqp_run")
public class EvaluationRun {

    /** 本次实际提交人，历史记录没有作者时保留为空。 */
    private String createdBy;

    /** 批次编号。 */
    @TableId(value = "run_id", type = IdType.INPUT)
    private String runId;

    /** 请求幂等键。 */
    private String intentKey;

    /** 预检摘要。 */
    private String planDigest;

    /** 冻结的计划正文。 */
    private String plan;

    /** 重跑或复测来源。 */
    private String parentId;

    /** 批次调度状态。 */
    private String status;

    /** 由数据库生成的创建时间。 */
    private LocalDateTime createdAt;
}
