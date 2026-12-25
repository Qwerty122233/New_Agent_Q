package agent.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

// 死循环检测器（精简版，参考 wudao core/src/loop/loop-safety.ts）。
// 纯内存状态、零 IO、单次 run 生命周期。识别两种最经典的 Agent 卡死：
//   1) identical_calls — 连续 3 次调用同一工具且参数一模一样
//   2) failure_streak  — 同一工具连续 3 次失败（isError == true）
public final class LoopSafety {

    static final int STREAK_THRESHOLD = 3;

    public record Verdict(String kind, String evidence) {
    }

    private record Entry(String name, String arguments, boolean isError) {
    }

    private final List<Entry> history = new ArrayList<>();

    public void record(ToolCall call, boolean isError) {
        history.add(new Entry(call.name(), call.arguments() == null ? "" : call.arguments(), isError));
    }

    public void reset() {
        history.clear();
    }

    public Optional<Verdict> detect() {
        int n = history.size();
        if (n < STREAK_THRESHOLD) {
            return Optional.empty();
        }
        Entry last = history.get(n - 1);
        boolean allSameTool = true;
        boolean allSameArgs = true;
        boolean allFailed = true;
        for (int i = n - STREAK_THRESHOLD; i < n; i++) {
            Entry e = history.get(i);
            if (!e.name().equals(last.name())) {
                allSameTool = false;
                break;
            }
            if (!e.arguments().equals(last.arguments())) {
                allSameArgs = false;
            }
            if (!e.isError()) {
                allFailed = false;
            }
        }
        if (!allSameTool) {
            return Optional.empty();
        }
        if (allSameArgs) {
            return Optional.of(new Verdict("identical_calls",
                    last.name() + " called " + STREAK_THRESHOLD + " times with identical arguments"));
        }
        if (allFailed) {
            return Optional.of(new Verdict("failure_streak",
                    last.name() + " failed " + STREAK_THRESHOLD + " consecutive times"));
        }
        return Optional.empty();
    }
}
