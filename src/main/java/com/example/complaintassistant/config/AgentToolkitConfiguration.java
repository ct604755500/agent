package com.example.complaintassistant.config;

import com.example.complaintassistant.infrastructure.agent.tool.ComplaintAgentTool;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.Toolkit;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 装配投诉助手可以调用的业务工具。 */
@Configuration
public class AgentToolkitConfiguration {

    /** 把选入该助手的工具 Bean 交给 AgentScope 识别其 @Tool 方法。 */
    @Bean
    public Toolkit complaintToolkit(@ComplaintAgentTool List<Object> tools) {
        Toolkit toolkit = new Toolkit();
        Map<String, String> toolDefinitions = new HashMap<>();
        for (Object tool : tools) {
            checkToolNames(tool, toolDefinitions);
            toolkit.registerTool(tool);
        }
        return toolkit;
    }

    /** AgentScope 2.0.4 会覆盖同名注册。用与 SDK 一致的命名规则提前报错。 */
    private static void checkToolNames(Object tool, Map<String, String> toolDefinitions) {
        if (tool instanceof AgentTool agentTool) {
            checkUniqueName(agentTool.getName(), tool.getClass().getName(), toolDefinitions);
            return;
        }

        for (Method method : tool.getClass().getDeclaredMethods()) {
            Tool annotation = method.getAnnotation(Tool.class);
            if (annotation != null) {
                String name = annotation.name().isEmpty() ? method.getName() : annotation.name();
                checkUniqueName(name, method.toGenericString(), toolDefinitions);
            }
        }
    }

    private static void checkUniqueName(
            String name, String definition, Map<String, String> toolDefinitions) {
        String previous = toolDefinitions.putIfAbsent(name, definition);
        if (previous != null) {
            throw new IllegalStateException(
                    "投诉助手工具名 [%s] 重复，冲突定义为 %s 和 %s".formatted(name, previous, definition));
        }
    }
}
