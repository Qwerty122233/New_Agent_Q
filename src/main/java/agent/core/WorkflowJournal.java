package agent.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

// Workflow 断点续跑日志（精简版，对应 wudao engine/src/workflow/journal.ts）。
// 踩坑根因：
//   1) 并发任务按完成顺序写入日志，重放时若不按调用序号 seq 重排，会导致步骤错位。
//   2) 脚本修改后继续用旧日志回放会命中脏缓存 → 用 sha256(prompt + opts) 当 key，
//      遇到首个 key 不匹配时截断后续日志，只保留未改动的合法前缀！
public final class WorkflowJournal {

    public record Entry(int seq, String key, String output) {
    }

    private final List<Entry> entries = new ArrayList<>();

    public static String contentKey(String prompt, String canonicalOpts) {
        String raw = (prompt == null ? "" : prompt) + "\n---\n" + (canonicalOpts == null ? "" : canonicalOpts);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 12);
        } catch (Exception e) {
            return Integer.toHexString(raw.hashCode());
        }
    }

    // 并发场景下可乱序追加
    public void append(int seq, String key, String output) {
        entries.add(new Entry(seq, key, output));
    }

    // 恢复时按 seq（调用顺序）重排，而不是追加/完成顺序
    public List<Entry> replayInOrder() {
        List<Entry> copy = new ArrayList<>(entries);
        copy.sort(Comparator.comparingInt(Entry::seq));
        return copy;
    }

    // 脚本变更校验：对照预期 key 列表，从首个不匹配的下标开始截断，保留未改动前缀
    public List<Entry> truncateOnMismatch(List<String> expectedKeys) {
        List<Entry> ordered = replayInOrder();
        int keep = 0;
        while (keep < ordered.size()
                && keep < expectedKeys.size()
                && ordered.get(keep).key().equals(expectedKeys.get(keep))) {
            keep++;
        }
        return new ArrayList<>(ordered.subList(0, keep));
    }
}
