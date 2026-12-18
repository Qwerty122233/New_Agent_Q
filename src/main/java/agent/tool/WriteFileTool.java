package agent.tool;

import agent.core.ToolSpec;

import java.nio.file.Files;
import java.nio.file.Path;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

public final class WriteFileTool implements Tool {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path root;

    public WriteFileTool(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    @Override
    public ToolSpec spec() {
        return new ToolSpec("write_file", "Write or overwrite a text file in the workspace. path is relative to the workspace root. content is the full file content to write.", """
    {"type":"object","properties":{"path":{"type":"string","description":"relative file path"},"content":{"type":"string","description":"full file content to write"}},"required":["path","content"]}
    """);
    }

    @Override
    public String execute(String argumentsJson) throws Exception {
        JsonNode args = JSON.readTree(argumentsJson);
        String rawPath = args.path("path").asText("");
        if (rawPath.isBlank()) {
            throw new IllegalArgumentException("path is required");
        }
        //取参数具体内容
        String content = args.path("content").asText("");
        //防逃逸检验
        Path file = root.resolve(rawPath).normalize();
        if (!file.startsWith(root)) {
            throw new IllegalArgumentException("path escapes workspace: " + rawPath);
        }
        //父目录不存在就先建
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Files.writeString(file, content);
        return "wrote " + content.length() + " chars to " + rawPath;
    }

    @Override
    public boolean destructive() {
        return true;
    }
}
