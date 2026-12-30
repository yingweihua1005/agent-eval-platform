package com.ai.aqp.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 注册工作台运行和模型裁判所需的配置对象。
 *
 * <p>集中注册强类型配置，配置不合法时阻止工作台启动。</p>
 */
@Configuration
@EnableConfigurationProperties({AqpProperties.class, JudgeProperties.class})
public class PropertiesConfiguration {
}
