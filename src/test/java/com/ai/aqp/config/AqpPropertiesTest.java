package com.ai.aqp.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * 核验评测服务的启动配置校验与凭据保护。
 *
 * <p>使用真实 Spring 配置绑定验证启动边界，避免口令出现在异常和日志中。</p>
 */
class AqpPropertiesTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfiguration.class)
            .withPropertyValues("aqp.password=control-password-123", "aqp.build=test", "aqp.agent-port=8080",
                    "aqp.agent-user=", "aqp.agent-password=");

    /** 验证未配置靶场凭据时配置对象仍可创建，成对配置时字符串表示不泄露账号及两端密码。 */
    @Test
    void validAnonymousAndAuthenticatedTargets() {
        context.run(ctx -> assertThat(ctx).hasSingleBean(AqpProperties.class));
        context.withPropertyValues("aqp.agent-user=tester", "aqp.agent-password=agent-password")
                .run(ctx -> assertThat(ctx.getBean(AqpProperties.class).toString())
                        .doesNotContain("control-password-123", "agent-password", "tester"));
    }

    /** 本机评测员可使用单字符口令，配置绑定也不限制长口令。 */
    @Test
    void acceptsShortAndLongPlatformPasswords() {
        for (String password : new String[]{"x", "a".repeat(1024)}) {
            context.withPropertyValues("aqp.password=" + password)
                    .run(ctx -> assertThat(ctx).hasSingleBean(AqpProperties.class));
        }
    }

    /** 工作台口令或靶场配置不合法时应拒绝启动。 */
    @Test
    void invalidConfigurationStopsStartup() {
        for (String bad : new String[]{"aqp.agent-port=0", "aqp.agent-port=65536", "aqp.build=",
                "aqp.agent-user=tester", "aqp.agent-password=unpaired", "aqp.password=",
                "aqp.password=non-ascii-password-中"}) {
            context.withPropertyValues(bad).run(ctx -> assertThat(ctx).hasFailed());
        }
    }
}
