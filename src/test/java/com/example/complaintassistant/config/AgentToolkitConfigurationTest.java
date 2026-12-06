package com.example.complaintassistant.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.complaintassistant.infrastructure.agent.tool.ComplaintAgentTool;
import com.example.complaintassistant.infrastructure.agent.tool.ComplaintStatusTool;
import com.example.complaintassistant.infrastructure.agent.tool.PolicySearchTool;
import com.example.complaintassistant.infrastructure.agent.tool.ReminderPreparationTool;
import com.example.complaintassistant.service.ComplaintService;
import com.example.complaintassistant.service.PolicyRetriever;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.Toolkit;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;

class AgentToolkitConfigurationTest {
    @Test
    void registersOnlyToolsSelectedForThisAgent() {
        new ApplicationContextRunner()
                .withUserConfiguration(
                        AgentToolkitConfiguration.class,
                        ComplaintStatusTool.class,
                        PolicySearchTool.class,
                        ReminderPreparationTool.class,
                        FixtureConfiguration.class)
                .withBean(ComplaintService.class, () -> mock(ComplaintService.class))
                .withBean(PolicyRetriever.class, () -> mock(PolicyRetriever.class))
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .run(
                        context -> {
                            assertThat(context).hasNotFailed();
                            Toolkit toolkit = context.getBean("complaintToolkit", Toolkit.class);
                            assertThat(toolkit.getToolNames())
                                    .containsExactlyInAnyOrder(
                                            ComplaintStatusTool.NAME,
                                            ComplaintStatusTool.FOLLOW_UP_NAME,
                                            PolicySearchTool.NAME,
                                            ReminderPreparationTool.NAME,
                                            "extra_tool");
                        });
    }

    @Test
    void failsStartupWhenTwoBeansDeclareTheSameToolName() {
        new ApplicationContextRunner()
                .withUserConfiguration(
                        AgentToolkitConfiguration.class,
                        FixtureConfiguration.class,
                        DuplicateToolConfiguration.class)
                .run(
                        context -> {
                            assertThat(context).hasFailed();
                            assertThat(context.getStartupFailure())
                                    .hasRootCauseInstanceOf(IllegalStateException.class)
                                    .hasStackTraceContaining("工具名 [extra_tool] 重复")
                                    .hasStackTraceContaining("ExtraTool");
                        });
    }

    @Test
    void rejectsDuplicateNamesWithinOneBeanIncludingDefaultMethodName() {
        assertThatThrownBy(
                        () ->
                                new AgentToolkitConfiguration()
                                        .complaintToolkit(List.of(new DuplicateMethodTool())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("工具名 [describe] 重复")
                .hasMessageContaining("alias")
                .hasMessageContaining("describe");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixtureConfiguration {
        @Bean
        @ComplaintAgentTool
        ExtraTool extraTool() {
            return new ExtraTool();
        }

        @Bean
        UnrelatedTool unrelatedTool() {
            return new UnrelatedTool();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class DuplicateToolConfiguration {
        @Bean
        @ComplaintAgentTool
        AgentTool duplicateTool() {
            AgentTool duplicate = mock(AgentTool.class);
            when(duplicate.getName()).thenReturn("extra_tool");
            return duplicate;
        }
    }

    static class ExtraTool {
        @Tool(name = "extra_tool", description = "测试装配的工具")
        public String describe() {
            return "extra";
        }
    }

    static class UnrelatedTool {
        @Tool(name = "unrelated_tool", description = "其他助手的工具")
        public String describe() {
            return "unrelated";
        }
    }

    static class DuplicateMethodTool {
        @Tool(description = "使用 Java 方法名作为工具名")
        public String describe() {
            return "default name";
        }

        @Tool(name = "describe", description = "显式声明相同的工具名")
        public String alias() {
            return "same name";
        }
    }
}
