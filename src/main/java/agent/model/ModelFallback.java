package agent.model;

import agent.core.Message;
import agent.core.ModelUsage;
import agent.core.ToolSpec;

import java.util.List;
import java.util.function.Consumer;

// 模型自动降级回退装饰器（对应 wudao packages/providers/src/model-fallback.ts）。
// 踩坑根因：单一模型/Provider 遇到限流或宕机时整个任务卡死；
// 通过 ModelClient 装饰器按顺序切换备用模型，对 AgentLoop 完全透明。
public final class ModelFallback implements ModelClient {

    public enum ReasoningReplayPolicy {
        NEVER,           // 默认：从不把 reasoning_content 回放给模型（防摘要/上下文膨胀）
        TOOL_CALL_TURNS, // 仅在带 tool_calls 的轮次按协议要求回放
        ALWAYS           // 始终回放
    }

    private final List<ModelClient> chain;
    private final ReasoningReplayPolicy replayPolicy;

    public ModelFallback(List<ModelClient> chain) {
        this(chain, ReasoningReplayPolicy.NEVER);
    }

    public ModelFallback(List<ModelClient> chain, ReasoningReplayPolicy replayPolicy) {
        if (chain == null || chain.isEmpty()) {
            throw new IllegalArgumentException("model chain must not be empty");
        }
        this.chain = List.copyOf(chain);
        this.replayPolicy = replayPolicy == null ? ReasoningReplayPolicy.NEVER : replayPolicy;
    }

    public ReasoningReplayPolicy replayPolicy() {
        return replayPolicy;
    }

    @Override
    public Message.Assistant complete(String systemPrompt, List<Message> messages, List<ToolSpec> tools) throws Exception {
        return complete(systemPrompt, messages, tools, c -> {
        }, u -> {
        }, r -> {
        });
    }

    @Override
    public Message.Assistant complete(String systemPrompt, List<Message> messages, List<ToolSpec> tools,
                                      Consumer<String> onText,
                                      Consumer<ModelUsage> onUsage,
                                      Consumer<String> onReasoning) throws Exception {
        Exception lastError = null;
        for (ModelClient candidate : chain) {
            try {
                return candidate.complete(systemPrompt, messages, tools, onText, onUsage, onReasoning);
            } catch (Exception e) {
                lastError = e;
            }
        }
        throw lastError;
    }
}
