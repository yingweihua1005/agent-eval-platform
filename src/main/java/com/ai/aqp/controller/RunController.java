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

/** 批次计划、调度与报告接口，负责 HTTP 参数绑定和结构校验。 */
@RestController
@RequestMapping("/aqp/v1")
@RequiredArgsConstructor
public class RunController {

    private final RunService service;

    /** 读取当前靶场与规则版本。 */
    @GetMapping("/target")
    public RunTarget target() {
        return service.target();
    }

    /** 预检，不写库也不调用靶场。 */
    @PostMapping("/runs/plan")
    public RunPreview preview(@Valid @RequestBody RunRequest request) {
        return service.preview(request);
    }

    /** 复核计划并创建执行记录。 */
    @PostMapping("/runs")
    public RunReceipt submit(@Valid @RequestBody RunSubmission submission,
            @RequestHeader("Idempotency-Key") UUID key) {
        return service.submit(submission, key);
    }

    /** 读取最近批次。 */
    @GetMapping("/runs")
    public List<RunSummary> recent() {
        return service.recent();
    }

    /** 读取批次及全部执行明细。 */
    @GetMapping("/runs/{id}")
    public RunDetail detail(@PathVariable UUID id) {
        return service.detail(id);
    }

    /** 读取指定执行的证据。 */
    @GetMapping("/trials/{id}/evidence")
    public TrialDetail evidence(@PathVariable UUID id) {
        return service.evidence(id);
    }

    /** 停止后续派发，允许已发请求收尾。 */
    @PostMapping("/runs/{id}:cancel")
    public void cancel(@PathVariable UUID id) {
        service.cancel(id);
    }
}
