package com.ai.aqp.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/** 预检与提交共用的运行请求。失败复测时按位置绑定原执行编号。 */
public record RunRequest(
        @NotEmpty @Size(max = 2500) List<@NotNull @Valid CaseItem> items,
        @Min(1) @Max(5) int repeats,
        UUID parentId,
        @NotNull @Size(max = 2500) List<@NotNull UUID> sourceTrials,
        UUID snapshotId,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        UUID sourceVersion,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        @jakarta.validation.constraints.Pattern(regexp="APPROVED|BANK") String selection,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        UUID versionId) {

    /** 旧请求默认使用原靶场，空版本字段不参与历史摘要。 */
    public RunRequest(List<CaseItem> items,int repeats,UUID parentId,List<UUID> sourceTrials,UUID snapshotId,
                      UUID sourceVersion,String selection) {
        this(items,repeats,parentId,sourceTrials,snapshotId,sourceVersion,selection,null);
    }

    /** 兼容未指定选测版本和全集范围的运行请求。 */
    public RunRequest(List<CaseItem> items,int repeats,UUID parentId,List<UUID> sourceTrials,UUID snapshotId) {
        this(items,repeats,parentId,sourceTrials,snapshotId,null,null);
    }

    /** 数据库分段写入、按序消费，对外始终是一个不可拆开计分的任务。 */
    public int partSize() { return Math.min(50,100/repeats)*repeats; }
    /** 按展开后的试次数向上取整，最后不足一段也计入。 */
    public int parts() { return Math.ceilDiv(items.size()*repeats,partSize()); }
}
