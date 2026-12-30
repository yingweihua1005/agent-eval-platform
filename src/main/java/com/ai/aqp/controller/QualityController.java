package com.ai.aqp.controller;

import com.ai.aqp.dto.*;
import com.ai.aqp.repository.QualityRepository;
import com.ai.aqp.service.QualityService;
import jakarta.validation.Valid;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** 提供在线质检、抽样策略调整和问题样本转为金标的接口。 */
@RestController
@RequestMapping("/aqp/v1/quality")
@RequiredArgsConstructor
public class QualityController {
    private final QualityService service;

    /**
     * 查询当前策略、指定版本的分组指标和可选的跨版本近期样本。
     *
     * @param version 质检策略版本号
     * @param samples 是否附带样本明细
     * @return 当前策略、历史版本、同步状态、所选版本的指标和可选近期样本
     * @param turn 人工队列跳转时指定的在线轮次
     * @param page 从零开始的页码
     * @param status 样本状态或差评
     * @param from 起始毫秒
     * @param until 截止毫秒，不包含
     */
    @GetMapping
    public Map<String,Object> dashboard(@RequestParam(required=false) Long version,
                                        @RequestParam(defaultValue="true") boolean samples,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="") String status,
            @RequestParam(defaultValue="0") long from,@RequestParam(defaultValue="9223372036854775807") long until,@RequestParam(required=false) UUID turn) {
        return service.dashboard(version,samples,page,status,from,until,turn);
    }

    /**
     * 发布新版本的抽样与分组策略。
     *
     * <p>提交基于当前版本的实验和抽检策略。</p>
     *
     * @param input 在线抽样和检索分组策略
     * @return 新版本的抽样与分组策略
     */
    @PostMapping("/policy")
    public ReviewPolicy change(@Valid @RequestBody ReviewPolicy input) {
        return service.change(input);
    }

    /**
     * 导入客服项目的业务金标用例。
     *
     * <p>幂等导入内置客服金标。</p>
     *
     * @return 客服项目的业务金标用例
     */
    @PostMapping("/import")
    public List<CaseItem> importGold() {
        return service.importGold();
    }

    /**
     * 将问题样本转为金标并发起复测。
     *
     * @param input 将问题样本转入题库的请求
     * @return 验证批次回执
     */
    @PostMapping("/promote")
    public RunReceipt promote(@Valid @RequestBody Promotion input) {
        return service.promote(input);
    }

    /**
     * 查询来源与验证批次的关联，无记录时为空。
     *
     * @param id 样本来源或验证批次编号
     * @return 来源与验证批次的关联，无记录时为空
     */
    @GetMapping("/links/{id}")
    public Optional<QualityRepository.Link> link(@PathVariable UUID id) {
        return service.link(id);
    }

    /**
     * 申请重试异常样本。
     *
     * <p>仅重新排队裁判异常的样本。</p>
     *
     * @param id 待重试样本的轮次编号
     * @return 重试申请是否生效的响应
     */
    @PostMapping("/retry/{id}")
    public Map<String,Boolean> retry(@PathVariable UUID id) {
        return Map.of("queued",service.retry(id));
    }
}
