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

    /**
     * 每个工具工具真正干活的入口
     * @param argumentsJson  大模型调用工具传来的json
     * @return   工具执行完毕后返回给模型的文本结果
     * @throws Exception
     */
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
                : new ProcessBuilder("sh", "-c", command);//类 unix系统都一样
        builder.directory(root.toFile());//把即将启动的子进程的工作目录，设置为 root 所指向的目录。
        builder.redirectErrorStream(true);//把错误输出（stderr）合并到正常输出（stdout）里
        Process process = builder.start();//真正拉起子进程开始执行命令
        //在后台线程里，用系统默认编码把子进程的所有输出完整读成字符串。
        Charset charset = Charset.forName(System.getProperty("native.encoding"));
        CompletableFuture<String> output = CompletableFuture.supplyAsync(() -> {
            try {
                return new String(process.getInputStream().readAllBytes(), charset);
            } catch (IOException e) {
                return "failed to read output: " + e.getMessage();
            }
        });
        //如果命令在这段时间内正常跑完了  finished的值就是true
        boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
        if (!finished) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);//先把子孙进程全部杀死
            process.destroyForcibly();//强杀process本身
            // destroyForcibly 只是发出终止信号（异步），进程不一定立刻死。
            // 不死透就返回的话，它还占着工作目录/文件句柄——等它真正退出再走。
            process.waitFor(2, TimeUnit.SECONDS);//再等两秒
            return "error: timed out after " + timeout.toSeconds() + "s";//给大模型返回明显的超时报错
        }
        //等后台读输出的异步线程把结果交出来，最多等 5 秒
        String text = output.get(5, TimeUnit.SECONDS);
        // 使用 ShellRecord 双端封顶窗口（保留头+尾，避免长输出把末尾的报错/汇总信息砍掉）
        text = ShellRecord.capOutput(text, MAX_CHARS);
        return "exit=" + process.exitValue() + "\n" + text;

    }
    @Override
    public boolean destructive() {
        return true;
    }
}
