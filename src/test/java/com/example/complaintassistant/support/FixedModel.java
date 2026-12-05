package com.example.complaintassistant.support;

import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import reactor.core.publisher.Flux;

/** 仅存在于 test 源集；生产没有 mock 模式或基于关键词的假模型分支。 */
public final class FixedModel implements Model {
    public static final String VALID = "请提供投诉单号。";
    private final String json;
    private final AtomicInteger calls = new AtomicInteger();

    public FixedModel(String json) {
        this.json = json;
    }

    @Override
    public Flux<ChatResponse> stream(
            List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
        calls.incrementAndGet();
        return Flux.just(
                ChatResponse.builder()
                        .id("fixture-response")
                        .content(List.of(TextBlock.builder().text(json).build()))
                        .finishReason("stop")
                        .build());
    }

    @Override
    public String getModelName() {
        return "fixture-model";
    }

    @Override
    public boolean supportsNativeStructuredOutput() {
        return true;
    }

    @Override
    public boolean supportsNativeStructuredOutputWithTools() {
        return true;
    }

    public int calls() {
        return calls.get();
    }
}
