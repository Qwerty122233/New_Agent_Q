package agent.core;

// 用真实 API 返回的 usage.prompt_tokens 校准粗估 token（对应 wudao compaction/usage-calibration.ts）。
// 解决 chars/4 对中文严重低估的问题：只要拿到过一次真实账单，后续估算就自动乘上修正系数。
public final class UsageCalibration {

    static final double MIN_RATIO = 0.5;
    static final double MAX_RATIO = 4.0;

    private double ratio = 1.0;

    public void observe(int estimatedTokens, int actualPromptTokens) {
        if (estimatedTokens <= 0 || actualPromptTokens <= 0) {
            return;
        }
        double raw = (double) actualPromptTokens / estimatedTokens;
        this.ratio = Math.max(MIN_RATIO, Math.min(MAX_RATIO, raw));
    }

    public double ratio() {
        return ratio;
    }

    public int calibrate(int estimatedTokens) {
        if (estimatedTokens <= 0) {
            return 0;
        }
        return (int) Math.ceil(estimatedTokens * ratio);
    }
}
