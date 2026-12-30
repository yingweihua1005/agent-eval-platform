package com.ai.aqp.security;

import jakarta.validation.constraints.*;

/**
 * 管理员编辑项目成员，一人一角色。
 * @param username 不可变登录名
 * @param displayName 实际姓名
 * @param role 授权角色
 * @param enabled 是否启用
 * @param revision 新建为零，修改须提交原版本
 * @param password 初始密码，修改时留空表示不重置
 */
public record UserChange(@NotNull @Pattern(regexp="[a-z][a-z0-9_.-]{2,39}") String username,
    @NotBlank @Size(max=60) String displayName,
    @NotNull @Pattern(regexp="admin|evaluator|reviewer|viewer") String role,
    @NotNull Boolean enabled,@NotNull @Min(0) Long revision,String password) {
    /** @return 不含口令的诊断标识 */
    @Override public String toString(){return "成员变更["+username+"]";}
}
