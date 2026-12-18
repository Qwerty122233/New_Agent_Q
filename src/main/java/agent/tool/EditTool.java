package agent.tool;

import agent.core.ToolSpec;

import java.nio.file.Files;
import java.nio.file.Path;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

public final class EditTool implements Tool {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path root;

    public EditTool(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    @Override
    public ToolSpec spec() {
        return new ToolSpec("edit", """
            Replace a unique string in a file. path is relative to the workspace root.
            old_string must appear exactly once in the file; add more surrounding context if it matches multiple times.
            """, """
            {"type":"object","properties":{"path":{"type":"string","description":"relative file path"},"old_string":{"type":"string","description":"exact text to replace, must be unique in the file"},"new_string":{"type":"string","description":"replacement text"}},"required":["path","old_string","new_string"]}
            """);
    }

    @Override
    public String execute(String argumentsJson) throws Exception {
        JsonNode args = JSON.readTree(argumentsJson);
        String rawPath = args.path("path").asText("");
        if (rawPath.isBlank()) {
            throw new IllegalArgumentException("path is required");
        }
        String oldString = args.path("old_string").asText("");
        if (oldString.isEmpty()) {
            throw new IllegalArgumentException("old_string must not be empty");
        }
        String newString = args.path("new_string").asText("");

        Path file = root.resolve(rawPath).normalize();
        if (!file.startsWith(root)) {
            throw new IllegalArgumentException("path escapes workspace: " + rawPath);
        }

        if (!Files.exists(file)) {
            throw new IllegalArgumentException("file not found: " + rawPath);
        }

        String content = Files.readString(file);

        int count = 0;
        for (int i = content.indexOf(oldString); i != -1; i = content.indexOf(oldString, i + 1)) {
            count++;
        }
        if (count == 0) {
            throw new IllegalArgumentException("old_string not found in " + rawPath);
        }
        if (count > 1) {
            throw new IllegalArgumentException("old_string is not unique in " + rawPath + " (found " + count + " times), add more context");
        }

        Files.writeString(file, content.replace(oldString, newString));
        return "replaced 1 occurrence in " + rawPath;
    }

    @Override
    public boolean destructive() {
        return false;
    }
}
