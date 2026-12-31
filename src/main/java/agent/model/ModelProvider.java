package agent.model;

import java.util.Map;

// 多 Provider 工厂骨架：集中管理各家模型厂商的默认地址、默认模型、是否免 key。
// 内核只认识 ModelClient 接口，换厂商时 AgentLoop / Tool / Summarizer / WorkflowRunner 零改动。
public final class ModelProvider {

    public record Spec(String name, String defaultBaseUrl, String defaultModel, boolean apiKeyOptional) {
    }

    // 内置厂商清单（除 anthropic 外，其余都走 OpenAI 兼容的 Chat Completions 协议）
    private static final Map<String, Spec> SPECS = Map.of(
            "deepseek", new Spec("deepseek", "https://api.deepseek.com", "deepseek-chat", false),
            "openai", new Spec("openai", "https://api.openai.com", "gpt-4o-mini", false),
            "qwen", new Spec("qwen", "https://dashscope.aliyuncs.com/compatible-mode", "qwen-plus", false),
            "ollama", new Spec("ollama", "http://localhost:11434", "qwen2.5-coder:7b", true),
            "anthropic", new Spec("anthropic", AnthropicClient.DEFAULT_BASE_URL, "claude-sonnet-4-20250514", false),
            "custom", new Spec("custom", null, "deepseek-chat", false)
    );

    private ModelProvider() {
    }
    //没传或全空格 → 默认回落 "deepseek"（兼容老 .env 配置）
    // 解析 provider 名称（空值默认 deepseek，大小写不敏感）。
    public static Spec resolveSpec(String rawProvider) {
        String key = (rawProvider == null || rawProvider.isBlank())
                ? "deepseek"
                : rawProvider.trim().toLowerCase();
        Spec spec = SPECS.get(key);
        if (spec == null) {
            throw new IllegalStateException("未知 AGENT_PROVIDER: " + rawProvider
                    + "（可选: deepseek / openai / qwen / ollama / anthropic / custom）");
        }
        return spec;
    }

    // 从环境变量 / .env 创建主模型客户端（留到 Main 接线时直接调用）
    public static ModelClient createFromEnv(ModelFallback.ReasoningReplayPolicy replayPolicy) {
        return create(
                DeepSeekClient.readSetting("AGENT_PROVIDER"),
                DeepSeekClient.readSetting("AGENT_API_KEY"),
                DeepSeekClient.readSetting("AGENT_BASE_URL"),
                DeepSeekClient.readSetting("AGENT_MODEL"),
                replayPolicy);
    }

    // 纯函数工厂：不直接读环境变量，方便单测与备用模型（AGENT_FALLBACK_PROVIDER / AGENT_FALLBACK_MODEL）复用。
    public static ModelClient create(String rawProvider,
                                     String apiKey,
                                     String baseUrlOverride,
                                     String modelOverride,
                                     ModelFallback.ReasoningReplayPolicy replayPolicy) {
        Spec spec = resolveSpec(rawProvider);
        String baseUrl = (baseUrlOverride != null && !baseUrlOverride.isBlank())
                ? baseUrlOverride.trim()
                : spec.defaultBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalStateException("provider=" + spec.name() + " 需要配置 AGENT_BASE_URL");
        }
        String model = (modelOverride != null && !modelOverride.isBlank())
                ? modelOverride.trim()
                : spec.defaultModel();
        String key = (apiKey == null) ? "" : apiKey.trim();
        if (key.isEmpty()) {
            if (spec.apiKeyOptional()) {
                key = "ollama";
            } else {
                throw new IllegalStateException("AGENT_API_KEY not set");
            }
        }
        if ("anthropic".equals(spec.name())) {
            return new AnthropicClient(key, baseUrl, model);
        }
        return new DeepSeekClient(key, baseUrl, model, replayPolicy);
    }
}
