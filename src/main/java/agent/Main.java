package agent;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

public final class Main {

    private static final int MAX_TURNS = 20;
    private static final int PREVIEW_CHARS = 200;

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        System.out.println(banner());
        if (args.length == 0) {
            System.out.println("用法: Main <任务描述>，例如: Main pom.xml 里有哪些依赖");
            return;
        }

        ModelClient model;
        try {
            model = DeepSeekClient.fromEnv();
        } catch (IllegalStateException e) {
            System.out.println("错误: " + e.getMessage() + "。请设置环境变量，或在当前目录的 .env 里写 AGENT_API_KEY=sk-...");
            System.exit(1);
            return;
        }

        Path root = Path.of("").toAbsolutePath();
        List<Tool> tools = List.of(new ReadFileTool(root), new ShellTool(root, Duration.ofSeconds(30)));
        AgentLoop loop = new AgentLoop(model, systemPrompt(root), tools, MAX_TURNS);

        String answer = loop.run(String.join(" ", args));

        printTrace(loop.messages());
        System.out.println("=== 回答 ===");
        System.out.println(answer);
    }

    static String banner() {
        return "new-agent 0.1.0 on Java " + Runtime.version().feature();
    }

    private static String systemPrompt(Path root) {
        return "You are a coding assistant working in the directory " + root + " on " + System.getProperty("os.name") + ". "
                + "Use read_file to read files and shell to run commands. "
                + "Inspect before answering; never claim something you did not verify. "
                + "Reply in the same language as the user.";
    }

    private static void printTrace(List<Message> messages) {
        System.out.println("=== 过程 ===");
        for (Message message : messages) {
            switch (message) {
                case Message.Assistant a -> {
                    for (ToolCall call : a.toolCalls()) {
                        System.out.println("-> 调用 " + call.name() + " " + preview(call.arguments()));
                    }
                }
                case Message.ToolResult t -> System.out.println("<- 结果 " + preview(t.content()));
                case Message.User u -> {
                }
            }
        }
    }

    private static String preview(String text) {
        String oneLine = text.replace('\r', ' ').replace('\n', ' ');
        return oneLine.length() <= PREVIEW_CHARS ? oneLine : oneLine.substring(0, PREVIEW_CHARS) + "...";
    }
}
