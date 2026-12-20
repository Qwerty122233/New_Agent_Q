package agent.tool;

import agent.core.ToolSpec;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

public final class ShellTool implements Tool {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_CHARS = 50_000;
    private final Path root;
    private final Duration timeout;

    public ShellTool(Path root,Duration timeout) {
        this.root = root.toAbsolutePath().normalize();
        this.timeout = timeout;
    }

    @Override
    public ToolSpec spec() {
        return new ToolSpec("shell", "Run a shell command in the workspace directory and return its exit code and output.", """
            {"type":"object","properties":{"command":{"type":"string","description":"the command line to run"}},"required":["command"]}
            """);
    }

    @Override
    public String execute(String argumentsJson) throws Exception {
        JsonNode args = JSON.readTree(argumentsJson);
        String command = args.path("command").asText("");
        if (command.isBlank()) {
            throw new IllegalArgumentException("command is required");
        }

        boolean windows = System.getProperty("os.name").toLowerCase().contains("win");
        ProcessBuilder builder = windows
                ? new ProcessBuilder("cmd.exe", "/c", command)
                : new ProcessBuilder("sh", "-c", command);
        builder.directory(root.toFile());
        builder.redirectErrorStream(true);
        Process process = builder.start();

        Charset charset = Charset.forName(System.getProperty("native.encoding"));
        CompletableFuture<String> output = CompletableFuture.supplyAsync(() -> {
            try {
                return new String(process.getInputStream().readAllBytes(), charset);
            } catch (IOException e) {
                return "failed to read output: " + e.getMessage();
            }
        });

        boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
        if (!finished) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            // destroyForcibly 只是发出终止信号（异步），进程不一定立刻死。
            // 不死透就返回的话，它还占着工作目录/文件句柄——等它真正退出再走。
            process.waitFor(2, TimeUnit.SECONDS);
            return "error: timed out after " + timeout.toSeconds() + "s";
        }

        String text = output.get(5, TimeUnit.SECONDS);
        if (text.length() > MAX_CHARS) {
            text = text.substring(0, MAX_CHARS) + "\n[truncated: " + text.length() + " chars total]";
        }
        return "exit=" + process.exitValue() + "\n" + text;

    }
    @Override
    public boolean destructive() {
        return true;
    }
}
