package agent.tool;

import agent.core.ToolSpec;

import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

public final class GlobTool implements Tool {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_RESULTS = 200;
    private final Path root;

    public GlobTool(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    @Override
    public ToolSpec spec() {
        return new ToolSpec("glob", """
        Find files by name pattern. pattern is a glob: **.java matches Java files at any depth, src/**/*.java matches a subtree, *.txt matches top level only. Returns matching paths relative to the workspace root, one per line.
        """, """
        {"type":"object","properties":{"pattern":{"type":"string","description":"glob pattern, e.g. **.java for all Java files, src/** for a subtree"}},"required":["pattern"]}
        """);
    }

    @Override
    public String execute(String argumentsJson) throws Exception {
        JsonNode args = JSON.readTree(argumentsJson);

        //判断是不是空字符串
        String pattern = args.path("pattern").asText("");
        if (pattern.isBlank()) {
            throw new IllegalArgumentException("pattern is required");
        }
        //把 root 下所有文件遍历一遍，挑出相对路径符合 glob 模式的那些，收集成列表返回。
        PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + pattern);
        List<String> matches = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(root)) {
            paths.filter(Files::isRegularFile)
                    .map(root::relativize)
                    .filter(matcher::matches)
                    .forEach(p -> matches.add(p.toString()));
        }
        matches.sort(null);
        int total = matches.size();
        List<String> shown = total > MAX_RESULTS ? matches.subList(0, MAX_RESULTS) : matches;
        //
        if (shown.isEmpty()) {
            return "no matches";
        }
        String result = String.join("\n", shown);
        if (total > MAX_RESULTS) {
            result += "\n... and " + (total - MAX_RESULTS) + " more, narrow the pattern";
        }
        return result;
    }
    @Override
    public boolean readOnly() {
        return true;
    }
}
