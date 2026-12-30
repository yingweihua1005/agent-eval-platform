package com.ai.aqp.security;

import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 从当前库的项目授权中解析的个人身份，权限与业务记录中的操作人分开。
 * @param name 不可修改的登录名
 * @param role 当前项目角色
 * @param revision 账号授权版本
 * @param project 当前控制库绑定的项目编号
 * @param title 项目显示名
 * @param managed 是否使用部署环境提供的服务凭据
 */
public record Member(String name,String role,long revision,String project,String title,boolean managed) {
    /** @return 管理员和评测人员可以编辑，均不得代替审核员 */
    public boolean editor() { return role.equals("admin") || role.equals("evaluator"); }

    /** @return 是否为独立审核身份 */
    public boolean reviewer() { return role.equals("reviewer"); }

    /** @return 同步写入的创建人，历史导入或后台运行时没有请求身份则留空 */
    public static String creator() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)
            return (String) attrs.getRequest().getAttribute("aqp.actor");
        return null;
    }
}
