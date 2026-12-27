package com.ai.aqp.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/** 用例修订，由 caseId 和 revision 联合定位。 */
@Getter
@Setter
@TableName("aqp_case_revision")
public class CaseRevision {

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
