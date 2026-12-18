package agent.tool;

import agent.core.ToolSpec;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

public final class GrepTool implements Tool {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_RESULTS = 100;
    private final Path root;

    public GrepTool(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    @Override
    public ToolSpec spec() {
        return new ToolSpec("grep", """
            Search file contents with a regex pattern. path is optional and limits the search to a file or
            directory relative to the workspace root (default: whole workspace).
            Returns matches as relative_path:line_number:line_content, one per line.
            """, """
            {"type":"object","properties":{"pattern":{"type":"string","description":"regular expression to search for"},"path":{"type":"string","description":"optional file or directory to search, relative to workspace root"}},"required":["pattern"]}
            """);
    }

    @Override
    public String execute(String argumentsJson) throws Exception {
        JsonNode args = JSON.readTree(argumentsJson);
        // pattern 编译，PatternSyntaxException → 友好错误
        String rawPattern = args.path("pattern").asText("");
        if (rawPattern.isBlank()) {
            throw new IllegalArgumentException("pattern is required");
        }
        Pattern regex;
        try {
            regex = Pattern.compile(rawPattern);
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException("invalid regex: " + e.getMessage());
        }

        String rawPath = args.path("path").asText("");
        Path base = rawPath.isBlank() ? root : root.resolve(rawPath).normalize();
        if (!base.startsWith(root)) {
            throw new IllegalArgumentException("path escapes workspace: " + rawPath);
        }
        if (!Files.exists(base)) {
            throw new IllegalArgumentException("path not found: " + rawPath);
        }

        List<String> matches = new ArrayList<>();
        if (Files.isRegularFile(base)) {
            grepFile(base, regex, matches);
        } else {
            try (Stream<Path> paths = Files.walk(base)) {
                Iterator<Path> it = paths.filter(Files::isRegularFile).iterator();
                while (it.hasNext() && matches.size() < MAX_RESULTS) {
                    grepFile(it.next(), regex, matches);
                }
            }
        }

        if (matches.isEmpty()) {
            return "no matches";
        }
        String result = String.join("\n", matches);
        if (matches.size() == MAX_RESULTS) {
            result += "\n... results truncated at " + MAX_RESULTS + ", narrow the pattern or path";
        }
        return result;
    }

    private void grepFile(Path file, Pattern regex, List<String> matches) {
        String content;
        try {
            content = Files.readString(file);
        } catch (Exception e) {
            return;
        }
        String rel = root.relativize(file).toString();
        String[] lines = content.split("\n", -1);
        for (int i = 0; i < lines.length && matches.size() < MAX_RESULTS; i++) {
            if (regex.matcher(lines[i]).find()) {
                matches.add(rel + ":" + (i + 1) + ":" + lines[i].trim());
            }
        }
    }

    @Override
    public boolean readOnly() {
        return true;
    }
}
