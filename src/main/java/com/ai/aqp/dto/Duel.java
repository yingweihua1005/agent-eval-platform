package com.ai.aqp.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;

/** 工作台双版本契约。实验变量必须预先声明，目标、版本、冻结题集均使用服务端持久化编号。 */
public final class Duel {
    /** 契约命名空间不承载运行状态。 */
    private Duel() {}

    /** 端口登记只接收服务端已授权的部署。 */
    public record Registration(@NotBlank @Size(max=80) String name,@Min(1) @Max(65535) int port) {}
    /** 乐观锁防止旧页面意外覆盖另一操作者的启停。 */
    public record Edit(@NotBlank @Size(max=80) String name,@NotNull Boolean enabled,@Min(1) int generation) {}
    /** 强制用户确认刚刚查看过的签名快照摘要。 */
    public record Freeze(@NotBlank @Size(max=80) String label,@NotBlank @Size(max=500) String note,
                         @Min(1) int generation,@NotBlank String digest) {}
    /** 目标状态与实时在线状态分开，后者每次探测时获取。 */
    public record Target(String id,String name,int port,boolean enabled,int generation) {}
    /** 版本不可变，保存冻结时的目标名称、操作人及时间。 */
    public record Version(String id,String targetId,String name,int port,String label,String note,
                          String manifest,String actor,String created) {}
    /** 真实清单及操作确认指纹，无密钥。 */
    public record Probe(Target target,String manifest,String digest) {}
    /** 固定版本展开全量；重复位置在执行前即建立一一映射。 */
    public record Request(@NotBlank @Size(max=100) String title,@NotNull UUID baseline,@NotNull UUID candidate,
            @NotNull UUID snapshotId,@Min(1) @Max(5) int repeats,
            @NotEmpty @Size(max=16) List<@NotBlank @Size(max=32) String> variables,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            UUID parentId) {}
    /** 预检签名由服务端重新生成，客户端不提供试次结果或清单。 */
    public record Submission(@NotNull @Valid Request request,@NotBlank String digest) {}
    /** 不同项列出修改前后的原始值；空串与缺项分别保留。 */
    public record Diff(String field,String before,String after) {}
    /** 按每侧的计划位置计数，实际纳入数由已验签的执行结果另行计算。 */
    public record Coverage(int positions,int tools,int arguments,int outcomes,int retrieval,int answers,
                           List<String> uncovered,boolean sufficient) {}
    /** 预检摘要绑定冻结题集、两侧环境、目标启停代次、执行参数及变量。 */
    public record Preview(String digest, String suite, int total,List<Diff> changes,List<String> warnings,Coverage coverage,String origin) {}
    /** 关系与计划摘要长期保留，状态从两个真实批次读取。 */
    public record Job(String id,Request request,String baseRun,String nextRun,String digest,
                      String actor,String created,String baseState,String nextState) {}
    /** 目录中不附带试次和回答。 */
    public record Catalog(List<Integer> ports,List<Target> targets,List<Version> versions,List<Job> jobs) {}
    /** 正向差值等于候选值减基线值，是否改善由方向决定。 */
    public record Delta(String id,String name,String unit,Double baseline,Double candidate,
                        Double delta,String change,int leftCount,int rightCount) {}
    /** 单题每个重复位置的对照，保留原始试次主键。 */
    public record Match(int position,int repeat,String before,String after,String change,String reason) {}
    /** 已配对样本的通过率与全量覆盖分列，无可比项时不给通过率。 */
    public record Summary(int total,int comparable,int improved,int regressed,int bothPass,int bothFail,
                          Double baseRate,Double nextRate,String status,List<String> warnings) {}
    /** 按实体等权汇总，缺少任意配对的实体整体排除。单位均为百分点。 */
    public record Interval(int entities,int complete,Double effect,Double lower,Double upper,String method) {}
    /** 原批报告可直接单独复算，派生差异不替代原判。 */
    public record Analysis(Job job,Version baseline,Version candidate,List<Diff> changes,Summary summary,
            List<Match> matches,List<Delta> metrics,Interval interval,Coverage coverage,String origin,com.ai.aqp.service.impl.ReportService.Report left,
            com.ai.aqp.service.impl.ReportService.Report right) {}
}
