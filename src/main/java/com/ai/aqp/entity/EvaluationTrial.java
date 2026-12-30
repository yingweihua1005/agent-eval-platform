package com.ai.aqp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/**
 * 保存批次中一道题某次重复执行的进度、耗时和判分结果。
 *
 * <p>每个问题每次重复各对应一条执行。</p>
 */
@Getter
@Setter
@TableName("aqp_trial")
public class EvaluationTrial {

    /** 执行编号兼靶场请求编号。 */
    @TableId(value = "trial_id", type = IdType.INPUT)
    private String trialId;

    /** 所属批次。 */
    private String runId;

    /** 从一开始的批内次序。 */
    private Integer positionNo;

    /** 题目及规则修订快照。 */
    private String spec;

    /** 执行状态。 */
    private String status;

    /** 领取时间。 */
    private LocalDateTime startedAt;

    /** 耗时毫秒，失联时为空。 */
    private Long durationMs;

    /** 结论和证据快照。 */
    private String result;
}
