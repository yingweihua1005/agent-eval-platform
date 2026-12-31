package com.ai.aqp.controller;

import com.ai.aqp.dto.RunDetail;
import com.ai.aqp.dto.RunPreview;
import com.ai.aqp.dto.RunReceipt;
import com.ai.aqp.dto.RunRequest;
import com.ai.aqp.dto.RunSubmission;
import com.ai.aqp.dto.RunSummary;
import com.ai.aqp.dto.RunTarget;
import com.ai.aqp.dto.TrialDetail;
import com.ai.aqp.service.RunService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 提供批次预检、提交、查询、取消及单次执行取证接口。
 *
 * <p>批次计划、调度与报告接口，负责 HTTP 参数绑定和结构校验。</p>
 */
@RestController
@RequestMapping("/aqp/v1")
@RequiredArgsConstructor
public class RunController {

    private final RunService service;

    /**
     * 返回受控原因和恢复时间，不暴露端点凭据。
     * @param id 批次编号
     * @return 批次等待原因与交付情况
     */
    @GetMapping("/runs/{id}/queue")
    public java.util.Map<String,Object> queue(@PathVariable UUID id) {
        return service.queue(id);
    }

    /**
     * 查询默认评测目标与判分版本。
     *
     * <p>读取当前靶场与规则版本。</p>
     *
     * @return 默认评测目标与判分版本
     */
    @GetMapping("/target")
    public RunTarget target() {
        return service.target();
    }

    /**
     * 预检批次请求。
     *
     * <p>校验用例范围并生成供页面确认的计划摘要。预检可能读取目标部署清单，不创建批次或提交问答。</p>
     *
     * @param request 批次用例、重复次数和来源信息
     * @return 展开后的执行规模、计划和确认摘要
     */
    @PostMapping("/runs/plan")
    public RunPreview preview(@Valid @RequestBody RunRequest request) {
        return service.preview(request);
    }

    /**
     * 确认计划并提交评测任务。
     *
     * @param submission 批次请求及预检摘要
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @return 新建或复用的批次编号回执
     */
    @PostMapping("/runs")
    public RunReceipt submit(@Valid @RequestBody RunSubmission submission,
            @RequestHeader("Idempotency-Key") UUID key) {
        return service.submit(submission, key);
    }

    /**
     * 列出最近提交的批次摘要。
     *
     * @return 最近提交的批次摘要
     */
    @GetMapping("/runs")
    public List<RunSummary> recent() {
        return service.recent();
    }

    /**
     * 查询批次计划与有序试次明细。
     *
     * @param id 评测批次编号
     * @return 批次计划与有序试次明细
     */
    @GetMapping("/runs/{id}")
    public RunDetail detail(@PathVariable UUID id) {
        return service.detail(id);
    }

    /**
     * 读取指定试次的回答与判分证据。
     *
     * @param id 评测试次编号
     * @return 指定试次的回答与判分证据
     */
    @GetMapping("/trials/{id}/evidence")
    public TrialDetail evidence(@PathVariable UUID id) {
        return service.evidence(id);
    }

    /**
     * 停止派发本批次尚未发出的试次，已发出的请求继续执行，接口不等待它们结束。
     *
     * @param id 评测批次编号
     */
    @PostMapping("/runs/{id}:cancel")
    public void cancel(@PathVariable UUID id) {
        service.cancel(id);
    }
}
