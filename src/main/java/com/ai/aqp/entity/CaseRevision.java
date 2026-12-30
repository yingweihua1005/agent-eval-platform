package com.ai.aqp.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/** 保存一道评测题在某次修订时的问题和判分条件。 */
@Getter
@Setter
@TableName("aqp_case_revision")
public class CaseRevision {

    /** 本次实际提交人，历史记录没有作者时保留为空。 */
    private String createdBy;

    /** 题目编号。 */
    private String caseId;

    /** 保存请求的幂等键。 */
    private String intentKey;

    /** 修订序号。 */
    private Integer revision;

    /** 问题与规则快照。 */
    private String spec;

    /** 由数据库生成的创建时间。 */
    private LocalDateTime createdAt;
}
