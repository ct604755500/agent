package com.example.complaintassistant.config;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** application.yml 中 app.openviking 下的配置，同一套部署的实例应使用同一个 namespace。 */
@ConfigurationProperties("app.openviking")
public record OpenVikingProperties(
        boolean enabled, URI baseUrl, String apiKey, String namespace, Duration timeout) {
    /** 只有开启 OpenViking 时才强制检查它的连接配置。 */
    public OpenVikingProperties {
        if (enabled) {
            if (apiKey == null || apiKey.isBlank()) {
                throw new IllegalArgumentException("启用 OpenViking 时必须配置 OPENVIKING_API_KEY");
            }
            if (baseUrl == null
                    || baseUrl.getHost() == null
                    || baseUrl.getUserInfo() != null
                    || baseUrl.getQuery() != null
                    || baseUrl.getFragment() != null
                    || !("http".equals(baseUrl.getScheme())
                            || "https".equals(baseUrl.getScheme()))) {
                throw new IllegalArgumentException("OPENVIKING_BASE_URL 必须是有效的 HTTP(S) 地址");
            }
            if (timeout == null || timeout.isNegative() || timeout.isZero()) {
                throw new IllegalArgumentException("app.openviking.timeout 必须大于零");
            }
        }
    }

    /** 配置对象出现在日志里时隐藏 Key。 */
    @Override
    public String toString() {
        return "OpenVikingProperties[enabled=" + enabled + ", credentials=REDACTED]";
    }
}
