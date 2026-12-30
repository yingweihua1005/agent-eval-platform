package com.ai.aqp.controller;

import com.ai.aqp.security.*;
import com.ai.aqp.client.TargetFleet;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** 当前项目的成员、连接和操作日志管理。管理路径只允许管理员访问。 */
@RestController
@RequestMapping("/aqp/v1")
@RequiredArgsConstructor
public class ManagementController {
    private final ProjectAccess access;
    private final TargetFleet fleet;

    /** @return 不含密码、密钥和对话的管理资料 */
    @GetMapping("/management/settings")
    public Map<String,Object> settings(){return access.overview();}

    /**
     * 新增成员或修改授权。
     * @param form 成员信息
     * @param actor 当前管理员
     */
    @PostMapping("/management/users")
    public void save(@Valid @RequestBody UserChange form,@RequestAttribute("aqp.actor") String actor){
        access.save(form,actor);
    }

    /**
     * 编辑当前项目资料。
     * @param form 项目变更
     * @param actor 当前管理员
     */
    @PostMapping("/management/project")
    public void project(@Valid @RequestBody ProjectChange form,@RequestAttribute("aqp.actor") String actor){
        access.project(form,actor);
    }

    /**
     * 修改已登记的连接，认证方式与目的地址仍由部署方授权。
     * @param port 受信任端口
     * @param environment 环境展示名
     * @param timeout 请求超时秒数
     * @param generation 目标原版本
     */
    public record Connection(@Min(1) @Max(65535) int port,@NotBlank @Size(max=40) String environment,
            @Min(1) @Max(90) int timeout,@Min(1) int generation){}

    /**
     * 更新受控连接设置。
     * @param form 目标参数
     * @param actor 当前管理员
     */
    @PostMapping("/management/connection")
    public void update(@Valid @RequestBody Connection form,@RequestAttribute("aqp.actor") String actor){
        fleet.client(form.port());
        access.connection(form.port(),form.environment().strip(),form.timeout(),form.generation(),actor);
    }

    /**
     * 仅本人凭旧密码修改登录口令。
     * @param form 原密码及新密码
     * @param member 当前成员身份
     */
    @PostMapping("/password")
    public void password(@RequestBody Map<String,String> form,@RequestAttribute("aqp.member") Member member){
        access.password(member,form.get("old"),form.get("next"));
    }
}
