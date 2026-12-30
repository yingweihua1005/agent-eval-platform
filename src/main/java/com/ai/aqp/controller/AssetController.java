package com.ai.aqp.controller;

import com.ai.aqp.dto.CaseItem;
import com.ai.aqp.dto.SuiteRequest;
import com.ai.aqp.dto.SuiteSnapshot;
import com.ai.aqp.service.AssetService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 提供题目修订保存、题库查询和题集冻结接口。
 *
 * <p>题库与固定题集接口，负责 HTTP 参数绑定和结构校验。</p>
 */
@RestController
@RequestMapping("/aqp/v1")
@RequiredArgsConstructor
public class AssetController {

    private final AssetService service;

    /**
     * 查询题库中各题的最新修订。
     *
     * @return 题库中各题的最新修订
     */
    @GetMapping("/cases")
    public List<CaseItem> cases() {
        return service.cases();
    }

    /**
     * 保存用例并生成修订。
     *
     * @param item 评测用例及其修订信息
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @return 已持久化的用例及修订号
     */
    @PostMapping("/cases")
    public CaseItem save(@Valid @RequestBody CaseItem item,
            @RequestHeader("Idempotency-Key") UUID key) {
        return service.save(item, key);
    }

    /**
     * 查询最近冻结的题集快照。
     *
     * @return 最近冻结的题集快照
     */
    @GetMapping("/suites")
    public List<SuiteSnapshot> suites() {
        return service.suites();
    }

    /**
     * 将有序用例冻结为可供批次引用的题集快照。
     *
     * @param suite 题集名称和有序用例
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @return 可供批次引用的题集快照
     */
    @PostMapping("/suites")
    public SuiteSnapshot freeze(@Valid @RequestBody SuiteRequest suite,
            @RequestHeader("Idempotency-Key") UUID key) {
        return service.freeze(suite, key);
    }
}
