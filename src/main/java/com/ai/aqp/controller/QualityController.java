package com.ai.aqp.controller;

import com.ai.aqp.dto.*;
import com.ai.aqp.repository.QualityRepository;
import com.ai.aqp.service.QualityService;
import jakarta.validation.Valid;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** 工作台内联查看质检、策略版本和复测来源。 */
@RestController
@RequestMapping("/aqp/v1/quality")
@RequiredArgsConstructor
public class QualityController {
    private final QualityService service;

    /** 查询指定版本的实验指标，支持省略样本正文。 */
    @GetMapping
    public Map<String,Object> dashboard(@RequestParam(required=false) Long version,
                                        @RequestParam(defaultValue="true") boolean samples) {
        return service.dashboard(version,samples);
    }

    /** 提交基于当前版本的实验和抽检策略。 */
    @PostMapping("/policy")
    public ReviewPolicy change(@Valid @RequestBody ReviewPolicy input) {
        return service.change(input);
    }

    /** 幂等导入内置客服金标。 */
    @PostMapping("/import")
    public List<CaseItem> importGold() {
        return service.importGold();
    }

    /** 将问题样本转为金标并发起首次验证。 */
    @PostMapping("/promote")
    public RunReceipt promote(@Valid @RequestBody Promotion input) {
        return service.promote(input);
    }

    /** 按来源或验证批次追溯转正记录。 */
    @GetMapping("/links/{id}")
    public Optional<QualityRepository.Link> link(@PathVariable UUID id) {
        return service.link(id);
    }

    /** 仅重新排队裁判异常的样本。 */
    @PostMapping("/retry/{id}")
    public Map<String,Boolean> retry(@PathVariable UUID id) {
        return Map.of("queued",service.retry(id));
    }
}
