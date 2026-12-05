package com.example.complaintassistant.config;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 同一部署的所有实例使用相同的 Redis 前缀，工作区模板由各实例本地提供。 */
@ConfigurationProperties("app.memory")
public record MemoryProperties(String keyPrefix, Path workspace) {
    public MemoryProperties {
        if (keyPrefix == null || keyPrefix.length() < 2 || !keyPrefix.endsWith(":")) {
            throw new IllegalArgumentException("app.memory.key-prefix 必须提供命名空间并以冒号结尾");
        }
        // SDK 会把前缀拼进 Redis 的键扫描模式，前缀必须能按字面使用。
        if (keyPrefix
                .chars()
                .anyMatch(
                        ch ->
                                "*?[]\\".indexOf(ch) >= 0
                                        || Character.isWhitespace(ch)
                                        || Character.isISOControl(ch))) {
            throw new IllegalArgumentException("app.memory.key-prefix 不能包含 Redis 通配符、空白或控制字符");
        }
        if (workspace == null) throw new IllegalArgumentException("缺少 app.memory.workspace");
    }
}
