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

/** 题库与固定题集接口，负责 HTTP 参数绑定和结构校验。 */
@RestController
@RequestMapping("/aqp/v1")
@RequiredArgsConstructor
public class AssetController {

    private final AssetService service;

    /** 每题的最新修订。 */
    @GetMapping("/cases")
    public List<CaseItem> cases() {
        return service.cases();
    }

    /** 新增题目或追加修订。 */
    @PostMapping("/cases")
    public CaseItem save(@Valid @RequestBody CaseItem item,
            @RequestHeader("Idempotency-Key") UUID key) {
        return service.save(item, key);
    }

    /** 最近的固定题集。 */
    @GetMapping("/suites")
    public List<SuiteSnapshot> suites() {
        return service.suites();
    }

    /** 校验修订并保存固定题集。 */
    @PostMapping("/suites")
    public SuiteSnapshot freeze(@Valid @RequestBody SuiteRequest suite,
            @RequestHeader("Idempotency-Key") UUID key) {
        return service.freeze(suite, key);
    }
}
