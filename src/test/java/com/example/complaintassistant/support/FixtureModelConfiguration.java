package com.example.complaintassistant.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** 模型替身只装配到测试节点，两个节点均使用正式的 RedisAgentStateStore。 */
@TestConfiguration(proxyBeanMethods = false)
public class FixtureModelConfiguration {
    @Bean
    @Primary
    FixtureModelFactory peerModelFactory() {
        return new FixtureModelFactory();
    }
}
