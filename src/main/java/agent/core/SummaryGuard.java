package agent.core;

// 摘要质量守卫（对应 wudao compaction/compaction-summary-guard.ts）。
// 宁可放弃一次压缩（保留原历史），也绝不把空白、跑偏或比原文还大的摘要写进账本。
public final class SummaryGuard {

    public sealed interface Verdict {
        record Accept() implements Verdict {
        }

        record Bail(String reason) implements Verdict {
        }
    }

    private SummaryGuard() {
    }

    // 检查摘要回复是否可安全落盘
    public static Verdict checkReply(String text, boolean hasToolCalls) {
        if (hasToolCalls) {
            return new Verdict.Bail("summarizer attempted tool call");
        }
        if (text == null || text.isBlank()) {
            return new Verdict.Bail("empty summary");
        }
        return new Verdict.Accept();
    }

    // 净收益检查：摘要本身必须严格小于它所替换的对话段，否则越压越大
    public static boolean isWorthCompacting(int spanTokens, int summaryTokens) {
        return summaryTokens > 0 && summaryTokens < spanTokens;
    }
}
