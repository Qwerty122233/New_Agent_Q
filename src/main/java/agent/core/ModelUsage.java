package agent.core;

// 单次模型调用返回的真实 token 用量（对应 DeepSeek / OpenAI 的 usage 字段）。
// 对按前缀缓存计费的模型（如 DeepSeek），cacheHitTokens 直接决定这轮调用省没省钱。
public record ModelUsage(int promptTokens, int completionTokens, int cacheHitTokens) {

    // KV cache 命中率百分比（0~100）；promptTokens <= 0 时返回 0，避免除零。
    public int cacheHitPercent() {
        if (promptTokens <= 0) {
            return 0;
        }
        return (int) Math.round(cacheHitTokens * 100.0 / promptTokens);
    }
}
