package com.example.complaintassistant.config;

import io.agentscope.extensions.redis.RedisDistributedStore;
import io.agentscope.harness.agent.DistributedStore;
import java.net.URI;
import java.time.Duration;
import javax.net.ssl.SSLParameters;
import org.springframework.boot.autoconfigure.data.redis.RedisConnectionDetails;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import redis.clients.jedis.ConnectionPoolConfig;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.RedisClient;

@Configuration
public class RedisStoreConfiguration {
    /** 用 Spring Boot 的 Redis 地址建 Jedis 客户端，让 AgentScope 连到同一套 Redis。 */
    @Bean(destroyMethod = "close")
    RedisClient agentRedis(RedisProperties properties, RedisConnectionDetails connections) {
        RedisConnectionDetails.Standalone endpoint = connections.getStandalone();
        if (endpoint == null
                || connections.getCluster() != null
                || connections.getSentinel() != null) {
            throw new IllegalStateException("请在 spring.data.redis.url 配置 Redis 主服务地址");
        }

        URI url = URI.create(properties.getUrl());
        SslBundle bundle = endpoint.getSslBundle();
        if ((bundle != null || properties.getSsl().isEnabled())
                && !"rediss".equals(url.getScheme())) {
            throw new IllegalStateException("Redis 启用 TLS 时，spring.data.redis.url 必须使用 rediss://");
        }

        int timeout = timeoutMillis(properties.getTimeout());
        ConnectionPoolConfig pool = new ConnectionPoolConfig();
        pool.setMaxWait(Duration.ofMillis(timeout));
        DefaultJedisClientConfig.Builder options =
                DefaultJedisClientConfig.builder()
                        .connectionTimeoutMillis(timeoutMillis(properties.getConnectTimeout()))
                        .socketTimeoutMillis(timeout);
        if ("rediss".equals(url.getScheme())) {
            SSLParameters tls = new SSLParameters();
            tls.setEndpointIdentificationAlgorithm("HTTPS");
            options.sslParameters(tls);
            if (bundle != null) {
                options.sslSocketFactory(bundle.createSslContext().getSocketFactory());
            }
        }

        return RedisClient.builder()
                .clientConfig(options.build())
                .poolConfig(pool)
                .fromURI(url)
                .build();
    }

    private static int timeoutMillis(Duration configured) {
        return Math.toIntExact(
                (configured == null ? Duration.ofSeconds(2) : configured).toMillis());
    }

    /** 提供 Redis 共享工作区，以及默认会话存储和旧会话迁移来源。 */
    @Bean
    DistributedStore distributedStore(RedisClient redis, MemoryProperties properties) {
        return RedisDistributedStore.fromJedis(redis, properties.keyPrefix());
    }
}
