package com.ai.aqp.controller;

import com.ai.aqp.dto.Duel.*;
import com.ai.aqp.service.impl.DuelService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** 工作台双版本接口。沿用编辑与审核角色边界，操作人由服务端认证写入。 */
@RestController
@RequestMapping("/aqp/v1/duels")
@RequiredArgsConstructor
public class DuelController {
    private final DuelService service;

    /** 目标、冻结版本及最近实验。 */
    @GetMapping
    public Catalog list(){return service.catalog();}

    /** 仅允许登记已验签端口。 */
    @PostMapping("/targets")
    public Target add(@Valid @RequestBody Registration input,@RequestAttribute("aqp.actor") String actor) {
        return service.register(input,actor);
    }

    /** 改名及启停以代次防覆盖。 */
    @PostMapping("/targets/{id}")
    public Target update(@PathVariable UUID id,@Valid @RequestBody Edit input,@RequestAttribute("aqp.actor") String actor) {
        return service.edit(id,input,actor);
    }

    /** 探测不自动创建版本。 */
    @GetMapping("/targets/{id}/probe")
    public Probe probe(@PathVariable UUID id){return service.probe(id);}

    /** 冻结前再次确认真实签名。 */
    @PostMapping("/targets/{id}/versions")
    public Version freeze(@PathVariable UUID id,@Valid @RequestBody Freeze input,@RequestAttribute("aqp.actor") String actor) {
        return service.freeze(id,input,actor);
    }

    /** 返回真实字段差异，供预先声明实验变量。 */
    @GetMapping("/differences")
    public List<Diff> differences(@RequestParam UUID baseline,@RequestParam UUID candidate){
        return service.differences(baseline,candidate);
    }

    /** 验证试次归属和在线目标身份，无法验证时前端只显示导出的历史证据。 */
    @GetMapping("/diagnostic")
    public java.util.Map<String,Object> diagnostic(@RequestParam UUID run,@RequestParam UUID trial) {
        return service.diagnostic(run,trial);
    }

    /** 预检规模、部署、审核与变量。 */
    @PostMapping("/plan")
    public Preview preview(@Valid @RequestBody Request input){return service.preview(input);}

    /** 幂等提交两侧运行。 */
    @PostMapping
    public Job run(@Valid @RequestBody Submission input,@RequestHeader("Idempotency-Key") UUID key,
                   @RequestAttribute("aqp.actor") String actor){return service.submit(input,key,actor);}

    /** 读取配对报告及完整证据。 */
    @GetMapping("/{id}")
    public Analysis report(@PathVariable UUID id){return service.analyze(id);}

    /** 停止两侧尚未派发的试次。 */
    @PostMapping("/{id}/cancel")
    public void cancel(@PathVariable UUID id){service.cancel(id);}
}
