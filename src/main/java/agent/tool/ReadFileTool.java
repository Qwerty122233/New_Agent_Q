package agent.tool;

import agent.core.ToolSpec;

import java.nio.file.Files;
import java.nio.file.Path;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

public final class ReadFileTool implements Tool {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_CHARS = 50_000;
    private final Path root;

    public ReadFileTool(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    /**
     * 我是谁  能干什么   要什么参数？
     * @return
     */
    @Override
    public ToolSpec spec() {
        return new ToolSpec("read_file", "Read a text file in the workspace. path is relative to the workspace root.", """
        {"type":"object","properties":{"path":{"type":"string","description":"relative file path"}},"required":["path"]}
        """);
    }
    /**
     * 具体执行过程
     * @param argumentsJson
     * @return
     * @throws Exception
     */
    @Override
    public String execute(String argumentsJson) throws Exception {
        JsonNode args = JSON.readTree(argumentsJson);
        String rawPath = args.path("path").asText("");
        if (rawPath.isBlank()) {
            throw new IllegalArgumentException("path is required");
        }
        Path file = root.resolve(rawPath).normalize();
        if (!file.startsWith(root)) throw new IllegalArgumentException("path escapes workspace: " + rawPath);
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("file not found: " + rawPath);
        }
        String content = Files.readString(file);
        if (content.length() > MAX_CHARS) {
            return content.substring(0, MAX_CHARS) + "\n[truncated: " + content.length() + " chars total]";
        }
        return content;
    }
    @Override
    public boolean readOnly() {
        return true;
    }
}
