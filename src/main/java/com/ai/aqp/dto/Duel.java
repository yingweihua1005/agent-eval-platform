package com.ai.aqp.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;

/**
 * 定义双版本实验从目标登记到配对分析所用的请求和响应类型。
 *
 * <p>工作台双版本契约。实验变量必须预先声明，目标、版本、冻结题集均使用服务端持久化编号。</p>
 */
public final class Duel {
    /** 契约命名空间不承载运行状态。 */
    private Duel() {}

    /**
     * 被测目标登记请求。
     *
     * <p>端口登记只接收服务端已授权的部署。</p>
     *
     * @param name 目标名称
     * @param port 本机监听端口
     */
    public record Registration(@NotBlank @Size(max=80) String name,@Min(1) @Max(65535) int port) {}
    /**
     * 被测目标修改请求。
     *
     * <p>乐观锁防止旧页面意外覆盖另一操作者的启停。</p>
     *
     * @param name 修改后的名称
     * @param enabled 是否允许使用
     * @param generation 页面读取到的目标版本号
     */
    public record Edit(@NotBlank @Size(max=80) String name,@NotNull Boolean enabled,@Min(1) int generation) {}
    /**
     * 将目标固化为可复现版本的请求。
     *
     * @param label 版本标签
     * @param note 冻结说明
     * @param generation 目标版本号
     * @param digest 已确认的探测摘要
     */
    public record Freeze(@NotBlank @Size(max=80) String label,@NotBlank @Size(max=500) String note,
                         @Min(1) int generation,@NotBlank String digest) {}
    /**
     * 可供对比实验选择的部署目标。
     *
     * <p>目标状态与实时在线状态分开，后者每次探测时获取。</p>
     *
     * @param id 目标编号
     * @param name 显示名称
     * @param port 服务端口
     * @param enabled 是否启用
     * @param generation 用于并发修改检查的版本号
     */
    public record Target(String id,String name,int port,boolean enabled,int generation) {}
    /**
     * 冻结时保存的部署版本。
     *
     * <p>版本不可变，保存冻结时的目标名称、操作人及时间。</p>
     *
     * @param id 版本编号
     * @param targetId 所属目标编号
     * @param name 目标名称
     * @param port 目标端口
     * @param label 版本标签
     * @param note 变更说明
     * @param manifest 运行清单原文
     * @param actor 冻结人
     * @param created 冻结时间
     */
    public record Version(String id,String targetId,String name,int port,String label,String note,
                          String manifest,String actor,String created) {}
    /**
     * 冻结前的目标探测结果。
     *
     * @param target 被探测目标
     * @param manifest 实际运行清单
     * @param digest 确认用摘要
     */
    public record Probe(Target target,String manifest,String digest) {}
    /**
     * 双版本对比的实验设计。
     *
     * <p>固定版本展开全量；重复位置在执行前即建立一一映射。</p>
     *
     * @param title 实验标题
     * @param baseline 基线版本编号
     * @param candidate 候选版本编号
     * @param snapshotId 固定题集编号
     * @param repeats 每题重复次数
     * @param variables 允许变化的实验因素
     * @param parentId 来源实验编号，首次实验为空
     */
    public record Request(@NotBlank @Size(max=100) String title,@NotNull UUID baseline,@NotNull UUID candidate,
            @NotNull UUID snapshotId,@Min(1) @Max(5) int repeats,
            @NotEmpty @Size(max=16) List<@NotBlank @Size(max=32) String> variables,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            UUID parentId) {}
    /**
     * 确认执行的对比实验。
     *
     * <p>预检签名由服务端重新生成，客户端不提供试次结果或清单。</p>
     *
     * @param request 原始实验请求
     * @param digest 预检生成的计划摘要
     */
    public record Submission(@NotNull @Valid Request request,@NotBlank String digest) {}
    /**
     * 两侧运行配置的一处差异。
     *
     * <p>不同项列出修改前后的原始值；空串与缺项分别保留。</p>
     *
     * @param field 配置项名称
     * @param before 基线值
     * @param after 候选值
     */
    public record Diff(String field,String before,String after) {}
    /**
     * 对比实验预期覆盖的判据数量。
     *
     * @param positions 每侧试次位置数
     * @param tools 工具选择位置数
     * @param arguments 参数核验位置数
     * @param outcomes 业务终态位置数
     * @param retrieval 检索位置数
     * @param answers 回答判定位置数
     * @param uncovered 未覆盖项
     * @param sufficient 是否满足覆盖要求
     */
    public record Coverage(int positions,int tools,int arguments,int outcomes,int retrieval,int answers,
                           List<String> uncovered,boolean sufficient) {}
    /**
     * 创建对比批次前的预检结果。
     *
     * <p>预检摘要绑定冻结题集、两侧环境、目标启停代次、执行参数及变量。</p>
     *
     * @param digest 预检摘要
     * @param suite 题集名称
     * @param total 两侧合计执行次数
     * @param changes 环境差异
     * @param warnings 注意事项
     * @param coverage 判据覆盖情况
     * @param origin 实验来源
     */
    public record Preview(String digest, String suite, int total,List<Diff> changes,List<String> warnings,Coverage coverage,String origin) {}
    /**
     * 双版本实验及其关联批次。
     *
     * <p>关系与计划摘要长期保留，状态从两个真实批次读取。</p>
     *
     * @param id 实验编号
     * @param request 实验配置
     * @param baseRun 基线批次编号
     * @param nextRun 候选批次编号
     * @param digest 提交摘要
     * @param actor 发起人
     * @param created 创建时间
     * @param baseState 基线批次状态
     * @param nextState 候选批次状态
     */
    public record Job(String id,Request request,String baseRun,String nextRun,String digest,
                      String actor,String created,String baseState,String nextState) {}
    /**
     * 对比工作台的目标与实验目录。
     *
     * <p>目录中不附带试次和回答。</p>
     *
     * @param ports 可选端口
     * @param targets 已登记目标
     * @param versions 冻结版本
     * @param jobs 历史实验
     */
    public record Catalog(List<Integer> ports,List<Target> targets,List<Version> versions,List<Job> jobs) {}
    /**
     * 两侧同一指标的变化。
     *
     * <p>正向差值等于候选值减基线值，是否改善由方向决定。</p>
     *
     * @param id 指标编号
     * @param name 指标名称
     * @param unit 计量单位
     * @param baseline 基线值
     * @param candidate 候选值
     * @param delta 候选减基线的差值
     * @param change 变化方向
     * @param leftCount 基线纳入数
     * @param rightCount 候选纳入数
     */
    public record Delta(String id,String name,String unit,Double baseline,Double candidate,
                        Double delta,String change,int leftCount,int rightCount) {}
    /**
     * 同一题同一次重复的配对结论。
     *
     * <p>单题每个重复位置的对照，保留原始试次主键。</p>
     *
     * @param position 展开后的位置序号
     * @param repeat 题内重复序号
     * @param before 基线试次编号
     * @param after 候选试次编号
     * @param change 变化分类
     * @param reason 分类依据
     */
    public record Match(int position,int repeat,String before,String after,String change,String reason) {}
    /**
     * 双版本配对判分汇总。
     *
     * <p>已配对样本的通过率与全量覆盖分列，无可比项时不给通过率。</p>
     *
     * @param total 全部配对数
     * @param comparable 可比配对数
     * @param improved 改善数
     * @param regressed 退化数
     * @param bothPass 双方通过数
     * @param bothFail 双方失败数
     * @param baseRate 基线通过率
     * @param nextRate 候选通过率
     * @param status 比较状态
     * @param warnings 比较限制说明
     */
    public record Summary(int total,int comparable,int improved,int regressed,int bothPass,int bothFail,
                          Double baseRate,Double nextRate,String status,List<String> warnings) {}
    /**
     * 按实体统计的效果差及区间。
     *
     * <p>按实体等权汇总，缺少任意配对的实体整体排除。单位均为百分点。</p>
     *
     * @param entities 实体总数
     * @param complete 配对完整的实体数
     * @param effect 效果差估计
     * @param lower 下界
     * @param upper 上界
     * @param method 估计方法
     */
    public record Interval(int entities,int complete,Double effect,Double lower,Double upper,String method) {}
    /**
     * 工作台展示的双版本对比报告。
     *
     * <p>原批报告可直接单独复算，派生差异不替代原判。</p>
     *
     * @param job 实验记录
     * @param baseline 基线版本
     * @param candidate 候选版本
     * @param changes 环境差异
     * @param summary 配对汇总
     * @param matches 逐次配对明细
     * @param metrics 指标差异
     * @param interval 效果估计区间
     * @param coverage 判据覆盖
     * @param origin 实验来源
     * @param left 基线原报告
     * @param right 候选原报告
     */
    public record Analysis(Job job,Version baseline,Version candidate,List<Diff> changes,Summary summary,
            List<Match> matches,List<Delta> metrics,Interval interval,Coverage coverage,String origin,com.ai.aqp.service.impl.ReportService.Report left,
            com.ai.aqp.service.impl.ReportService.Report right) {}
}
