package com.ai.aqp.config;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 模型裁判的调用配置。
 *
 * <p>裁判独立配置，避免将工作台身份或被测模型的密钥转给第三方。</p>
 *
 * @param url 裁判接口地址
 * @param key 访问密钥
 * @param model 裁判模型名
 */
@ConfigurationProperties("aqp.judge")
public record JudgeProperties(String url, String key, String model) {

    /**
     * 校验并初始化模型裁判的调用配置。
     *
     * <p>规范化未配置项，限制远端裁判使用 HTTPS，仅主机名为 127.0.0.1 时允许 HTTP。</p>
     *
     * @param url 裁判接口地址
     * @param key 访问密钥
     * @param model 裁判模型名
     */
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

    /**
     * 判断模型裁判配置是否齐全。
     *
     * <p>同时具备地址和模型名才允许发起盲评或金标判分。</p>
     *
     * @return 地址和模型名均非空时返回 true，此处不发请求，也不要求密钥非空
     */
    public boolean ready() { return !url.isBlank() && !model.isBlank(); }

    /**
     * 生成不含密钥的裁判配置说明。
     *
     * <p>仅展示裁判模型名，避免日志带出密钥。</p>
     *
     * @return 不含密钥的裁判配置说明
     */
    @Override
    public String toString() { return "JudgeProperties[model=" + model + "]"; }
}
