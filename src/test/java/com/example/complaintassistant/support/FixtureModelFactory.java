package com.example.complaintassistant.support;

import com.example.complaintassistant.config.AgentProperties;
import com.example.complaintassistant.config.DashScopeModelFactory;
import io.agentscope.core.message.Msg;
import io.agentscope.core.model.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import reactor.core.publisher.Flux;

/** Agent 始终持有同一模型对象。测试可以切换模拟响应，无需重建 Agent。 */
public final class FixtureModelFactory extends DashScopeModelFactory implements Model {
    private volatile Model delegate = new FixedModel(FixedModel.VALID);
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger creations = new AtomicInteger();

    public void use(Model model) {
        delegate = model;
        calls.set(0);
    }

    public int calls() {
        return calls.get();
    }

    public int creations() {
        return creations.get();
    }

    @Override
    public Model create(AgentProperties properties) {
        creations.incrementAndGet();
        return this;
    }

    @Override
    public String getModelName() {
        return delegate.getModelName();
    }

    @Override
    public boolean supportsNativeStructuredOutput() {
        return delegate.supportsNativeStructuredOutput();
    }

    @Override
    public boolean supportsNativeStructuredOutputWithTools() {
        return delegate.supportsNativeStructuredOutputWithTools();
    }

    @Override
    public Flux<ChatResponse> stream(
            List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
        calls.incrementAndGet();
        return delegate.stream(messages, tools, options);
    }
}
