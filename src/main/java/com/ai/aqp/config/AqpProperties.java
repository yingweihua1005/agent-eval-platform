package com.ai.aqp.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.nio.charset.StandardCharsets;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 评测服务的访问与目标配置。
 *
 * <p>评测端身份与靶场身份分开绑定，计划中仅允许出现构建标识与端口。</p>
 *
 * @param password 评测员登录口令
 * @param agentPort 默认被测服务端口
 * @param agentUser 调用被测服务的账号
 * @param agentPassword 被测账号口令
 * @param build 期望的构建标识
 */
@Validated
@ConfigurationProperties("aqp")
public record AqpProperties(
        String password,
        @Min(1) @Max(65535) int agentPort,
        String agentUser,
        String agentPassword,
        @NotBlank String build) {

    /**
     * 检查工作台密码是否符合配置要求。
     *
     * <p>在布尔属性上做校验，避免启动失败时输出被拒绝的口令原文。</p>
     *
     * @return 工作台密码是否符合配置要求
     */
    @AssertTrue(message = "请将 AQP_PASSWORD 设置为非空白的 ASCII 口令")
    public boolean isPasswordValid() {
        return password != null && !password.isBlank()
                && StandardCharsets.US_ASCII.newEncoder().canEncode(password);
    }

    /**
     * 检查被测账号配置是否有效。
     *
     * <p>靶场可以匿名访问，启用身份认证时必须同时配置用户名与密码。</p>
     *
     * @return 被测账号配置是否有效
     */
    @AssertTrue(message = "请成对设置 AQP_AGENT_USER 和 AQP_AGENT_PASSWORD")
    public boolean isAccountValid() {
        return agentUser != null && agentPassword != null && agentUser.isBlank() == agentPassword.isBlank();
    }

    /**
     * 生成隐藏凭据的配置说明。
     *
     * <p>日志只展示端口和构建标识，隐藏两套身份凭据。</p>
     *
     * @return 隐藏凭据的配置说明
     */
    @Override
    public String toString() {
        return "AqpProperties[agentPort=" + agentPort + ", build=" + build + "]";
    }
}
