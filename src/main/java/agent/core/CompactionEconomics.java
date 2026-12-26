package agent.core;

// 压缩经济学定价器（精简版，对应 wudao compaction/compaction-economics.ts）。
// 踩坑根因：只看占用率触发压缩，会过早打碎暖前缀并支付约 10 倍 cache-write 重读溢价；
// 本类用纯算术判断“这次压缩到底划不划算”，并用“缓存债”抑制连续反复压缩。
public final class CompactionEconomics {

    static final double DEFAULT_CACHE_WRITE_READ_RATIO = 10.0; // DeepSeek miss/hit 价差量级
    static final int WINDOW_RESERVE_TOKENS = 16_384;           // 逼近硬上限时无条件压缩
    static final int SUMMARY_MEMO_TOKENS = 1_000;              // 压缩前预估摘要回填大小

    public record Decision(boolean compact, String reason, double breakevenRequests, int savingTokens) {
    }

    private final double cacheWriteReadRatio;
    private int carriedDebtTokens = 0;

    public CompactionEconomics() {
        this(DEFAULT_CACHE_WRITE_READ_RATIO);
    }

    public CompactionEconomics(double cacheWriteReadRatio) {
        this.cacheWriteReadRatio = Math.max(1.0, cacheWriteReadRatio);
    }

    public int carriedDebtTokens() {
        return carriedDebtTokens;
    }

    public void recordRequestServed(int savingPerRequest) {
        if (savingPerRequest > 0) {
            carriedDebtTokens = Math.max(0, carriedDebtTokens - savingPerRequest);
        }
    }

    public void recordCompacted(int survivingPrefixTokens) {
        carriedDebtTokens += (int) Math.ceil(survivingPrefixTokens * (cacheWriteReadRatio - 1.0));
    }

    public Decision decide(int currentTokens, int contextWindow, int archiveTokens, int expectedRemainingRequests) {
        int saving = archiveTokens - SUMMARY_MEMO_TOKENS;
        if (currentTokens >= contextWindow - WINDOW_RESERVE_TOKENS) {
            return new Decision(true, "window_protection", 0.0, saving);
        }
        if (saving <= 0) {
            return new Decision(false, "non_positive_saving", Double.POSITIVE_INFINITY, saving);
        }
        int survivingPrefix = Math.max(0, currentTokens - archiveTokens + SUMMARY_MEMO_TOKENS);
        double writePremium = survivingPrefix * (cacheWriteReadRatio - 1.0);
        double combinedBreakeven = (writePremium + carriedDebtTokens) / saving;
        if (combinedBreakeven <= expectedRemainingRequests) {
            return new Decision(true, "economic", combinedBreakeven, saving);
        }
        String reason = carriedDebtTokens > 0 ? "deferred_carried_debt" : "deferred_economic";
        return new Decision(false, reason, combinedBreakeven, saving);
    }
}
