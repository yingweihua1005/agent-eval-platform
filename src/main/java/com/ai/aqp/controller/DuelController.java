package com.ai.aqp.controller;

import com.ai.aqp.dto.Duel.*;
import com.ai.aqp.service.impl.DuelService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * 提供被测目标登记、版本冻结、双版本实验调度和报告查询接口。
 *
 * <p>工作台双版本接口。沿用编辑与审核角色边界，操作人由服务端认证写入。</p>
 */
@RestController
@RequestMapping("/aqp/v1/duels")
@RequiredArgsConstructor
public class DuelController {
    private final DuelService service;

    /**
     * 查询对比实验目录。
     *
     * @return 对比实验目录
     */
    @GetMapping
    public Catalog list(){return service.catalog();}

    /**
     * 登记可供评测的部署目标。
     *
     * <p>仅允许登记已验签端口。</p>
     *
     * @param input 被测目标登记请求
     * @param actor 执行操作的认证账号
     * @return 可供评测的部署目标
     */
    @PostMapping("/targets")
    public Target add(@Valid @RequestBody Registration input,@RequestAttribute("aqp.actor") String actor) {
        return service.register(input,actor);
    }

    /**
     * 更新目标名称或启用状态。
     *
     * @param id 被测目标编号
     * @param input 被测目标修改请求
     * @param actor 执行操作的认证账号
     * @return 修改后的目标
     */
    @PostMapping("/targets/{id}")
    public Target update(@PathVariable UUID id,@Valid @RequestBody Edit input,@RequestAttribute("aqp.actor") String actor) {
        return service.edit(id,input,actor);
    }

    /**
     * 探测目标当前的运行清单与确认摘要。
     *
     * <p>探测不自动创建版本。</p>
     *
     * @param id 被测目标编号
     * @return 目标当前的运行清单与确认摘要
     */
    @GetMapping("/targets/{id}/probe")
    public Probe probe(@PathVariable UUID id){return service.probe(id);}

    /**
     * 将已确认的部署冻结为不可变的目标版本。
     *
     * @param id 被测目标编号
     * @param input 将目标固化为可复现版本的请求
     * @param actor 执行操作的认证账号
     * @return 不可变的目标版本
     */
    @PostMapping("/targets/{id}/versions")
    public Version freeze(@PathVariable UUID id,@Valid @RequestBody Freeze input,@RequestAttribute("aqp.actor") String actor) {
        return service.freeze(id,input,actor);
    }

    /**
     * 列出基线与候选版本的配置差异。
     *
     * <p>返回真实字段差异，供预先声明实验变量。</p>
     *
     * @param baseline 基线版本编号
     * @param candidate 候选版本编号
     * @return 基线与候选版本的配置差异
     */
    @GetMapping("/differences")
    public List<Diff> differences(@RequestParam UUID baseline,@RequestParam UUID candidate){
        return service.differences(baseline,candidate);
    }

    /**
     * 获取指定批次内试次的诊断入口信息，供前端定位问答端的执行记录。
     *
     * @param run 评测批次编号
     * @param trial 评测试次编号
     * @return 入口是否可用，可用时还包含目标端口、轮次号和尝试号
     */
    @GetMapping("/diagnostic")
    public java.util.Map<String,Object> diagnostic(@RequestParam UUID run,@RequestParam UUID trial) {
        return service.diagnostic(run,trial);
    }

    /**
     * 预检对比实验。
     *
     * @param input 双版本对比的实验设计
     * @return 两侧的差异、覆盖情况和确认摘要
     */
    @PostMapping("/plan")
    public Preview preview(@Valid @RequestBody Request input){return service.preview(input);}

    /**
     * 提交双版本实验。
     *
     * <p>幂等提交两侧运行。</p>
     *
     * @param input 确认执行的对比实验
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @param actor 执行操作的认证账号
     * @return 关联两侧批次的实验记录
     */
    @PostMapping
    public Job run(@Valid @RequestBody Submission input,@RequestHeader("Idempotency-Key") UUID key,
                   @RequestAttribute("aqp.actor") String actor){return service.submit(input,key,actor);}

    /**
     * 生成双版本配对分析报告。
     *
     * @param id 双版本实验编号
     * @return 双版本配对分析报告
     */
    @GetMapping("/{id}")
    public Analysis report(@PathVariable UUID id){return service.analyze(id);}

    /**
     * 请求取消实验两侧尚未派发的试次。
     *
     * @param id 双版本实验编号
     */
    @PostMapping("/{id}/cancel")
    public void cancel(@PathVariable UUID id){service.cancel(id);}
}
