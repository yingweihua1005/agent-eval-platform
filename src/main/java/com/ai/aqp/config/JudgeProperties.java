package com.ai.aqp.config;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 裁判独立配置，避免将工作台身份或被测模型的密钥转给第三方。 */
@ConfigurationProperties("aqp.judge")
public record JudgeProperties(String url, String key, String model) {

    /** 规范化未配置项，限制远端裁判使用 HTTPS，仅本机回环允许 HTTP。 */
    public JudgeProperties {
        url = url == null ? "" : url;
        key = key == null ? "" : key;
        model = model == null ? "" : model;
        if (!url.isBlank()) {
            var uri = URI.create(url);
            if (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null
                    || !("https".equals(uri.getScheme()) || ("http".equals(uri.getScheme())
                    && "127.0.0.1".equals(uri.getHost()))) || model.isBlank()) {
                throw new IllegalArgumentException("请配置 HTTPS 或本机回环裁判端点及模型名");
            }
        }
    }

    /** 同时具备地址和模型名才允许发起盲评或金标判分。 */
    public boolean ready() { return !url.isBlank() && !model.isBlank(); }

    /** 仅展示裁判模型名，避免日志带出密钥。 */
    @Override
    public String toString() { return "JudgeProperties[model=" + model + "]"; }
}
