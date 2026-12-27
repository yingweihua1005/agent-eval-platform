package com.ai.aqp.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.nio.charset.StandardCharsets;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** 评测端身份与靶场身份分开绑定，计划中仅允许出现构建标识与端口。 */
@Validated
@ConfigurationProperties("aqp")
public record AqpProperties(
        String password,
        @Min(1) @Max(65535) int agentPort,
        String agentUser,
        String agentPassword,
        @NotBlank String build) {

    /** 在布尔属性上做校验，避免启动失败时输出被拒绝的口令原文。 */
    @AssertTrue(message = "请设置至少 16 位 ASCII 的 AQP_PASSWORD")
    public boolean isPasswordValid() {
        return password != null && !password.isBlank() && password.length() >= 16
                && StandardCharsets.US_ASCII.newEncoder().canEncode(password);
    }

    /** 靶场可以匿名访问，启用身份认证时必须同时配置用户名与密码。 */
    @AssertTrue(message = "请成对设置 AQP_AGENT_USER 和 AQP_AGENT_PASSWORD")
    public boolean isAccountValid() {
        return agentUser != null && agentPassword != null && agentUser.isBlank() == agentPassword.isBlank();
    }

    /** 日志只展示端口和构建标识，隐藏两套身份凭据。 */
    @Override
    public String toString() {
        return "AqpProperties[agentPort=" + agentPort + ", build=" + build + "]";
    }
}
