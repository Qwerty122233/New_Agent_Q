package agent.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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

    private static final ObjectMapper JSON = new ObjectMapper();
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

    // 用校验后的合法前缀替换当前内存 entries（避免脚本改过之后新旧同 seq 并存）
    public void replaceEntries(List<Entry> next) {
        entries.clear();
        if (next != null) {
            entries.addAll(next);
        }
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

    // 把当前 entries 按 seq 顺序写成 JSONL（先写临时文件再原子替换，防止写到一半崩溃毁掉旧日志）。
    public void save(Path file) throws IOException {
        if (file == null) {
            return;
        }
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        StringBuilder sb = new StringBuilder();
        for (Entry entry : replayInOrder()) {
            ObjectNode node = JSON.createObjectNode();
            node.put("seq", entry.seq());
            node.put("key", entry.key());
            node.put("output", entry.output() == null ? "" : entry.output());
            sb.append(node).append('\n');
        }
        //-----------------先写临时文件   再原子替换
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");//生成临时路径
        Files.writeString(tmp, sb.toString(), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    // 从 JSONL 文件加载恢复出 WorkflowJournal；文件不存在返回空日志，忽略空行和坏行。
    public static WorkflowJournal load(Path file) {
        WorkflowJournal journal = new WorkflowJournal();
        if (file == null || !Files.isRegularFile(file)) {
            return journal;
        }
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    JsonNode node = JSON.readTree(line);
                    if (!node.has("seq") || !node.has("key")) {
                        continue;
                    }
                    int seq = node.path("seq").asInt();
                    String key = node.path("key").asText();
                    String output = node.path("output").asText("");
                    journal.append(seq, key, output);
                } catch (Exception ignored) {
                    // 容忍崩溃时写入一半的损坏行
                }
            }
        } catch (IOException ignored) {
            return journal;
        }
        return journal;
    }
}
