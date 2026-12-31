package com.ai.aqp.service;

import com.ai.aqp.dto.RunDetail;
import com.ai.aqp.dto.RunPreview;
import com.ai.aqp.dto.RunReceipt;
import com.ai.aqp.dto.RunRequest;
import com.ai.aqp.dto.RunSubmission;
import com.ai.aqp.dto.RunSummary;
import com.ai.aqp.dto.RunTarget;
import com.ai.aqp.dto.TrialDetail;
import java.util.List;
import java.util.UUID;

/** 定义评测批次的预检、提交、结果查询及取消操作。 */
public interface RunService {

    /**
     * 查询默认评测目标与判分版本。
     *
     * <p>读取当前靶场与规则版本。</p>
     *
     * @return 默认评测目标与判分版本
     */
    RunTarget target();

    /**
     * 客服队首阻塞信息及终帧交付统计。
     * @param id 批次编号
     * @return 只读状态，非客服批次为空
     */
    java.util.Map<String,Object> queue(UUID id);

    /**
     * 预检批次请求。
     *
     * <p>按请求核对题集快照、父批次和目标环境。读取部署清单后计算计划摘要，供正式提交时复核。</p>
     *
     * @param request 批次用例、重复次数和来源信息
     * @return 展开后的执行规模、计划和确认摘要
     */
    RunPreview preview(RunRequest request);

    /**
     * 确认计划并提交评测任务。
     *
     * @param submission 批次请求及预检摘要
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @return 新建或复用的批次编号回执
     */
    RunReceipt submit(RunSubmission submission, UUID key);

    /**
     * 列出最近提交的批次摘要。
     *
     * @return 最近提交的批次摘要
     */
    List<RunSummary> recent();

    /**
     * 查询批次计划与有序试次明细。
     *
     * @param id 评测批次编号
     * @return 批次计划与有序试次明细
     */
    RunDetail detail(UUID id);

    /**
     * 读取指定试次的回答与判分证据。
     *
     * @param id 评测试次编号
     * @return 指定试次的回答与判分证据
     */
    TrialDetail evidence(UUID id);

    /**
     * 请求停止后续派发，在途任务结束后再由执行器关闭批次。配对实验会同时处理两侧。
     *
     * @param id 评测批次编号
     */
    void cancel(UUID id);
}
