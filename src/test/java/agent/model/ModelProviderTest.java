package agent.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ModelProviderTest {

    @Test
    void resolvesKnownProviderDefaults() {
        assertEquals("deepseek", ModelProvider.resolveSpec(null).name());
        assertEquals("deepseek", ModelProvider.resolveSpec("  ").name());
        assertEquals("https://api.openai.com", ModelProvider.resolveSpec("OpenAI").defaultBaseUrl());
        assertEquals("https://dashscope.aliyuncs.com/compatible-mode", ModelProvider.resolveSpec("qwen").defaultBaseUrl());
        assertEquals("http://localhost:11434", ModelProvider.resolveSpec("ollama").defaultBaseUrl());
        assertEquals(AnthropicClient.DEFAULT_BASE_URL, ModelProvider.resolveSpec("anthropic").defaultBaseUrl());
    }

    @Test
    void routesAnthropicToAnthropicClientAndOthersToOpenAiCompatibleClient() {
        ModelClient claude = ModelProvider.create("anthropic", "sk-ant", null, null, ModelFallback.ReasoningReplayPolicy.NEVER);
        assertInstanceOf(AnthropicClient.class, claude);

        ModelClient openai = ModelProvider.create("openai", "sk-oa", null, null, ModelFallback.ReasoningReplayPolicy.NEVER);
        assertInstanceOf(DeepSeekClient.class, openai);

        // ollama 本地运行允许不填 API key
        ModelClient local = ModelProvider.create("ollama", "", null, null, ModelFallback.ReasoningReplayPolicy.NEVER);
        assertInstanceOf(DeepSeekClient.class, local);
    }

    @Test
    void failsFastOnInvalidProviderMissingKeyOrMissingCustomBaseUrl() {
        assertThrows(IllegalStateException.class, () -> ModelProvider.resolveSpec("unknown-vendor"));
        assertThrows(IllegalStateException.class,
                () -> ModelProvider.create("openai", "", null, null, ModelFallback.ReasoningReplayPolicy.NEVER));
        assertThrows(IllegalStateException.class,
                () -> ModelProvider.create("custom", "sk-x", "", null, ModelFallback.ReasoningReplayPolicy.NEVER));
    }
}
