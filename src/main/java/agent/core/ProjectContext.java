package agent.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

// 项目上下文加载器（对应 wudao engine/src/services/project-context.ts）。
// 启动时读取工作根目录下的 AGENTS.md 一次，拼进 systemPrompt 的固定尾部，
// 整个会话期间内容不变，不破坏 KV cache 前缀字节稳定性。
public final class ProjectContext {

    static final String FILE_NAME = "AGENTS.md";
    static final int DEFAULT_MAX_CHARS = 8_000;

    private ProjectContext() {
    }
    //按指定的字数上限 maxChars 读取 root/AGENTS.md：
    public static String load(Path root) {
        return load(root, DEFAULT_MAX_CHARS);
    }

    public static String load(Path root, int maxChars) {
        if (root == null || maxChars <= 0) {
            return "";
        }
        Path file = root.resolve(FILE_NAME);
        if (!Files.isRegularFile(file)) {
            return "";
        }
        String content;
        try {
            content = Files.readString(file, StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "";
        }
        if (content.isEmpty()) {
            return "";
        }
        if (content.length() > maxChars) {
            content = content.substring(0, maxChars) + "\n...[truncated]";
        }
        return "\n\n<project-context source=\"" + FILE_NAME + "\">\n"
                + content
                + "\n</project-context>";
    }
}
