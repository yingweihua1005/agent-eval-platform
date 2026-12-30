package com.ai.aqp.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/**
 * 评测批次的题目和执行参数。
 *
 * <p>预检与提交共用的运行请求。失败复测时按位置绑定原执行编号。</p>
 *
 * @param items 有序用例
 * @param repeats 每题重复次数
 * @param parentId 父批次编号
 * @param sourceTrials 对应的来源试次编号
 * @param snapshotId 题集快照编号
 * @param sourceVersion 选取部分题目时的来源题集快照编号，与被测部署版本 versionId 分开
 * @param selection 题库或项目回归范围。基础和历史问题回归仅供分析，全量回归还须绑定回归快照。普通选题为空
 * @param versionId 目标版本编号
 */
public record RunRequest(
        @NotEmpty @Size(max = 2500) List<@NotNull @Valid CaseItem> items,
        @Min(1) @Max(5) int repeats,
        UUID parentId,
        @NotNull @Size(max = 2500) List<@NotNull UUID> sourceTrials,
        UUID snapshotId,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        UUID sourceVersion,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        @jakarta.validation.constraints.Pattern(regexp="APPROVED|BANK|BASE_CASE|BAD_CASE|FULL_REGRESSION") String selection,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        UUID versionId) {

    /**
     * 构造评测批次的题目和执行参数。
     *
     * <p>旧请求默认使用原靶场，空版本字段不参与历史摘要。</p>
     *
     * @param items 有序用例
     * @param repeats 每题重复次数
     * @param parentId 父批次编号
     * @param sourceTrials 对应的来源试次编号
     * @param snapshotId 题集快照编号
     * @param sourceVersion 来源版本
     * @param selection 题目选择条件
     */
    public RunRequest(List<CaseItem> items,int repeats,UUID parentId,List<UUID> sourceTrials,UUID snapshotId,
                      UUID sourceVersion,String selection) {
        this(items,repeats,parentId,sourceTrials,snapshotId,sourceVersion,selection,null);
    }

    /**
     * 构造评测批次的题目和执行参数。
     *
     * <p>兼容未指定选测版本和全集范围的运行请求。</p>
     *
     * @param items 有序用例
     * @param repeats 每题重复次数
     * @param parentId 父批次编号
     * @param sourceTrials 对应的来源试次编号
     * @param snapshotId 题集快照编号
     */
    public RunRequest(List<CaseItem> items,int repeats,UUID parentId,List<UUID> sourceTrials,UUID snapshotId) {
        this(items,repeats,parentId,sourceTrials,snapshotId,null,null);
    }

    /**
     * 按整题计算每段的试次容量。每段最多 50 题、100 次执行，同一题的重复执行放在同一段。
     *
     * @return 每段可容纳的试次数
     */
    public int partSize() { return Math.min(50,100/repeats)*repeats; }
    /**
     * 计算本批次展开后的分段总数。
     *
     * <p>按展开后的试次数向上取整，最后不足一段也计入。</p>
     *
     * @return 本批次展开后的分段总数
     */
    public int parts() { return Math.ceilDiv(items.size()*repeats,partSize()); }
}
