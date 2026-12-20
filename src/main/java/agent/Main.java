package agent;

import agent.core.AgentLoop;
import agent.core.Compactor;
import agent.core.Message;
import agent.core.PermissionGate;
import agent.core.ToolCall;
import agent.model.DeepSeekClient;
import agent.model.ModelClient;
import agent.store.SessionStore;
import agent.tool.*;

import java.io.BufferedReader;
import java.io.InputStreamReader;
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

        ModelClient model;
        try {
            model = DeepSeekClient.fromEnv();
        } catch (IllegalStateException e) {
            System.out.println("错误: " + e.getMessage() + "。请在 .env 里写 AGENT_API_KEY=sk-...");
            System.exit(1);
            return;
        }

        Path root = Path.of("").toAbsolutePath();
        List<Tool> tools = List.of(new ReadFileTool(root), new WriteFileTool(root), new EditTool(root), new GlobTool(root), new GrepTool(root), new ShellTool(root, Duration.ofSeconds(30)));

        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        PermissionGate gate = (tool, call) -> {
            if (!tool.destructive()) return true;
            System.out.print("允许执行 " + call.name() + " " + call.arguments() + " ? [y/n] ");
            try {
                return "y".equalsIgnoreCase(in.readLine());
            } catch (java.io.IOException e) {
                return false;
            }
        };

        AgentLoop loop = new AgentLoop(model, systemPrompt(root), tools, MAX_TURNS, gate, System.out::print,
                new Compactor(4000, 30));

        SessionStore store = new SessionStore(Path.of("session.jsonl"));//在指定文件下面存档
        List<Message> history = store.load();//所有的历史
        if (!history.isEmpty()) { //如果是第一次就不。。。
            loop.restore(history);//把历史塞进AgentLoop的消息列表，模型下次调用就能看到前文
            System.out.println("已恢复上次会话（" + history.size() + " 条消息）");
        }

        System.out.println("输入 exit 退出");

        while (true) {
            System.out.print("you> ");
            String line = in.readLine();
            if (line == null || line.equals("exit")) break;
            if (line.isBlank()) continue;
            int before = loop.messages().size();
            System.out.print("agent> ");
            String answer = loop.run(line);
            System.out.println();
            List<Message> newMessages = loop.messages().subList(before, loop.messages().size());
            printTrace(newMessages);
            for (Message m : newMessages) {
                store.append(m);
            }
        }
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
    //打印过程
    private static void printTrace(List<Message> messages) {
        System.out.println("------------------下面是调用printTrace----------------");
        for (Message message : messages) {
            switch (message) {
                case Message.Assistant a -> {
                    for (ToolCall call : a.toolCalls()) {
                        System.out.println("  -> 调用 " + call.name() + " " + preview(call.arguments()));
                    }
                }
                case Message.ToolResult t -> System.out.println("  <- 结果 " + preview(t.content()));
                case Message.Summary s -> System.out.println("  == 压缩摘要 " + preview(s.text()));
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
