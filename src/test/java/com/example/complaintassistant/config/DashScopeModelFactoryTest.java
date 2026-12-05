package com.example.complaintassistant.config;

import static org.junit.jupiter.api.Assertions.*;

import io.agentscope.core.model.Model;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

class DashScopeModelFactoryTest {
    @Test
    void actualDashScopeAdapterCanBeConstructedWithoutSendingRequests() {
        AgentProperties properties =
                new AgentProperties(
                        "dashscope:fixture-model",
                        "fixture-key",
                        null,
                        Duration.ofSeconds(10),
                        1500,
                        0.1);
        Model model = new DashScopeModelFactory().create(properties);
        assertEquals("fixture-model", model.getModelName());
        assertFalse(properties.toString().contains("fixture-key"));
    }

    @Test
    void rejectsUnsafeEndpointAndUnboundedTimeoutAtConfigurationBoundary() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new AgentProperties(
                                "m", "key", "http://localhost", Duration.ofSeconds(10), 1500, 0.1));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new AgentProperties(
                                "m",
                                "key",
                                "https://example.com",
                                Duration.ofMinutes(20),
                                1500,
                                0.1));
    }

    @Test
    void missingModelNameFailsDuringSpringConfigurationBinding() {
        new ApplicationContextRunner()
                .withUserConfiguration(PropertiesConfiguration.class)
                .withPropertyValues(
                        "app.agent.timeout=10s",
                        "app.agent.max-tokens=1500",
                        "app.agent.temperature=0.1")
                .run(
                        context -> {
                            org.assertj.core.api.Assertions.assertThat(context).hasFailed();
                            org.assertj.core.api.Assertions.assertThat(context.getStartupFailure())
                                    .hasRootCauseMessage("app.agent.model-name 必须配置");
                        });
    }

    @Test
    void startupConfigurationCanReadDashScopeEnvironmentKey() {
        new ApplicationContextRunner()
                .withInitializer(
                        context -> {
                            String sourceName =
                                    StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
                            context.getEnvironment()
                                    .getPropertySources()
                                    .replace(
                                            sourceName,
                                            new SystemEnvironmentPropertySource(
                                                    sourceName,
                                                    Map.of(
                                                            "DASHSCOPE_API_KEY",
                                                            "fixture-environment-key")));
                            new ConfigDataApplicationContextInitializer().initialize(context);
                        })
                .withUserConfiguration(PropertiesConfiguration.class)
                .withPropertyValues("app.agent.model-name=dashscope:fixture-model")
                .run(
                        context -> {
                            org.assertj.core.api.Assertions.assertThat(context).hasNotFailed();
                            AgentProperties properties = context.getBean(AgentProperties.class);
                            assertEquals("fixture-environment-key", properties.apiKey());
                            assertEquals(
                                    "fixture-model",
                                    new DashScopeModelFactory().create(properties).getModelName());
                        });
    }

    @Test
    void missingApiKeyFailsDuringSpringConfigurationBinding() {
        new ApplicationContextRunner()
                .withUserConfiguration(PropertiesConfiguration.class)
                .withPropertyValues(
                        "app.agent.model-name=fixture-model",
                        "app.agent.api-key=",
                        "app.agent.timeout=10s",
                        "app.agent.max-tokens=1500",
                        "app.agent.temperature=0.1")
                .run(
                        context -> {
                            org.assertj.core.api.Assertions.assertThat(context).hasFailed();
                            org.assertj.core.api.Assertions.assertThat(context.getStartupFailure())
                                    .hasRootCauseMessage(
                                            "请配置 app.agent.api-key 或设置 DASHSCOPE_API_KEY");
                        });
    }

    @EnableConfigurationProperties(AgentProperties.class)
    static class PropertiesConfiguration {}
}
