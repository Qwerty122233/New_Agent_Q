package agent.tool;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

// 持久 Shell 记录与封顶输出窗（精简版，对应 wudao core/src/tools/persistent-shell.ts）。
// 踩坑根因：
//   1) 操作系统会复用 PID，用旧 PID 认领/杀进程会误伤陌生进程 → 永不存 PID，改用内容哈希 identity。
//   2) 后台长命令持续刷日志会把磁盘写爆 → 输出维护 head + tail 有界封顶窗口。
public final class ShellRecord {

    public static final int DEFAULT_WINDOW_BYTES = 4096;

    // 永不包含 pid 字段；identity 由 command + createdAt 唯一决定
    public record Record(String identity, String command, long createdAtMs) {
    }

    private ShellRecord() {
    }

    public static Record create(String command, long createdAtMs) {
        String raw = command + "\n@" + createdAtMs;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8));
            return new Record("sh-" + HexFormat.of().formatHex(digest, 0, 8), command, createdAtMs);
        } catch (Exception e) {
            return new Record("sh-" + Integer.toHexString(raw.hashCode()), command, createdAtMs);
        }
    }

    // 封顶窗口：超过 maxChars 时只保留头 half + 省略提示 + 尾 half，永不无限膨胀
    public static String capOutput(String output, int maxChars) {
        if (output == null || output.length() <= maxChars || maxChars <= 0) {
            return output == null ? "" : output;
        }
        int headLen = maxChars / 2;
        int tailLen = maxChars - headLen;
        int omitted = output.length() - headLen - tailLen;
        return output.substring(0, headLen)
                + "\n[... " + omitted + " chars truncated ...]\n"
                + output.substring(output.length() - tailLen);
    }
}
