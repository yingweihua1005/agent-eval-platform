package com.ai.aqp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/** 评测批次，一次提交对应一条记录。 */
@Getter
@Setter
@TableName("aqp_run")
public class EvaluationRun {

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
