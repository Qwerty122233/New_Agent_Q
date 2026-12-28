package agent;

import agent.core.AgentLoop;
import agent.core.CompactionEconomics;
import agent.core.Compactor;
import agent.core.LoopEvent;
import agent.core.Message;
import agent.core.PermissionDecision;
import agent.core.PermissionGate;
import agent.core.PermissionMode;
import agent.core.PermissionPolicy;
import agent.core.ProjectContext;
import agent.core.SessionTree;
import agent.core.SidecarAuditor;
import agent.core.SkillLoader;
import agent.core.Summarizer;
import agent.core.Terminal;
import agent.model.DeepSeekClient;
import agent.model.ModelClient;
import agent.model.ModelFallback;
import agent.store.SessionRepair;
import agent.store.SessionStore;
import agent.tool.*;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

public final class Main {

    private static final int MAX_TURNS = 20;
    private static final int PREVIEW_CHARS = 200;

    // 压缩配置：策略值放在 Main，loop 只接收（参考 wudao ADR 0002）
    private static final int CONTEXT_WINDOW = 64_000;     // 模型上下文窗口（token）
    private static final int RESERVE_TOKENS = 16_384;     // 预留缓冲（pi 的取值）
    private static final int KEEP_RECENT_TOKENS = 20_000; // 压缩时保留的最近原文（pi 的默认值）
    // 思考：TokenCounter 没算 system prompt 和工具 schema，RESERVE_TOKENS 要不要多留一些？
    // 思考：如果 CONTEXT_WINDOW - RESERVE_TOKENS < KEEP_RECENT_TOKENS 会怎样？要不要在启动时校验？

    private Main() {
    }
    public static void main(String[] args) throws Exception {
        System.out.println(banner());//欢迎标语
        ModelClient model;
        try {
            ModelClient primary = DeepSeekClient.fromEnv();
            String fallbackName = DeepSeekClient.readSetting("AGENT_FALLBACK_MODEL");//读取你是否配置了“备用模型”的名字
            if (fallbackName != null && !fallbackName.isBlank()) {
                //用同一份 AGENT_API_KEY 和 DeepSeek 接口地址，再创建一个指定模型名（fallbackName）的 DeepSeekClient 客户端对象，当作备用模型传给 ModelFallback。
                //用两个防止只用一个模型时，它一遇到限流、超时或宕机，整个任务就直接报错卡死
                model = new ModelFallback(List.of(primary, DeepSeekClient.fromEnv(fallbackName)));
                System.out.println("备用模型已启用: " + fallbackName);
            } else {
                model = primary;
            }
        } catch (IllegalStateException e) {
            System.out.println("错误: " + e.getMessage() + "。请在 .env 里写 AGENT_API_KEY=sk-...");
            System.exit(1);
            return;
        }
        Path root = Path.of("").toAbsolutePath();
        List<Tool> baseTools = List.of(new ReadFileTool(root), new WriteFileTool(root), new EditTool(root), new GlobTool(root), new GrepTool(root), new ShellTool(root, Duration.ofSeconds(30)));
        TodoTool todoTool = new TodoTool();
        List<Tool> tools = new ArrayList<>(baseTools);
        tools.add(todoTool);
        tools.add(new TaskTool(model, baseTools, 8));

        PermissionMode mode = parseMode(args); //启动模式  主要是用来询问怎么使用工具的
        boolean sidecarEnabled = hasFlag(args, "--sidecar");//检查这次工具调用本事是不是危险的
        SidecarAuditor auditor = sidecarEnabled ? new SidecarAuditor(model) : null;
        PermissionPolicy policy = new PermissionPolicy(
                mode,
                Set.of(),
                Set.of(),
                Set.of(),
                PermissionPolicy.defaultDenyRules(),
                PermissionPolicy.defaultAskRules());
        System.out.println("权限模式: " + mode + (sidecarEnabled ? " (sidecar 已开启)" : ""));

        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        //gate的值在后面传进去
        PermissionGate gate = (tool, call) -> switch (policy.decide(tool, call)) {
            case PermissionDecision.Allow ignored -> {
                if (auditor != null && !tool.readOnly()) {
                    SidecarAuditor.Risk risk = auditor.assess(call);
                    if (risk == SidecarAuditor.Risk.HIGH) {
                        synchronized (in) {
                            System.out.print("  [安全审计 HIGH] 允许执行 " + call.name() + " " + call.arguments() + " ? [y/n] ");
                            try {
                                yield "y".equalsIgnoreCase(in.readLine());
                            } catch (java.io.IOException e) {
                                yield false;
                            }
                        }
                    }
                }
                yield true;
            }
            case PermissionDecision.Deny d -> {
                System.out.println("  [拒绝] " + call.name() + " (" + d.reason() + ")");
                yield false;
            }
            case PermissionDecision.Ask a -> {
                // 加锁防止 ASK 模式下并发只读工具同时抢读 System.in
                synchronized (in) {
                    System.out.print("允许执行 " + call.name() + " " + call.arguments() + " (" + a.reason() + ") ? [y/n] ");
                    try {
                        yield "y".equalsIgnoreCase(in.readLine());
                    } catch (java.io.IOException e) {
                        yield false;
                    }
                }
            }
        };

        // 摘要器：目前和对话共用同一个模型；以后可以换成更便宜的 ModelClient
        Summarizer summarizer = new Summarizer(model);

        // Compactor 保留：L1 每轮截断，L3 是摘要连续失败时的兜底
        AgentLoop loop = new AgentLoop(model, systemPrompt(root), tools, MAX_TURNS, gate, chunk -> {},
                new Compactor(4000, 30), summarizer, CONTEXT_WINDOW, RESERVE_TOKENS, KEEP_RECENT_TOKENS);
        loop.setStopGate(todoTool.stopGate());
        loop.setCompactionEconomics(new CompactionEconomics());

        SessionStore store = new SessionStore(Path.of("session.jsonl"));//在指定文件下面存档
        List<Message> history = SessionRepair.repairOrphanedToolCalls(store.load());//加载并修复悬空 tool_call
        if (!history.isEmpty()) { //如果没有对话历史就不用塞进去
            loop.restore(history);//把历史塞进AgentLoop的消息列表，模型下次调用就能看到前文
            System.out.println("已恢复上次会话（" + history.size() + " 条消息）");
        }

        System.out.println("输入 exit 退出");

        while (true) {
            System.out.print("you> ");
            String line = in.readLine();
            if (line == null || line.equals("exit")) break;
            if (line.isBlank()) continue;
            if (line.equals("/history")) {
                List<Message> current = loop.messages();
                if (current.isEmpty()) {
                    System.out.println("(当前会话为空)");
                } else {
                    for (int i = 0; i < current.size(); i++) {
                        Message m = current.get(i);
                        String label = switch (m) {
                            case Message.User u -> "User      " + preview(u.content());
                            case Message.Assistant a -> a.toolCalls().isEmpty()
                                    ? "Assistant " + preview(a.content())
                                    : "Assistant [toolCalls=" + a.toolCalls().size() + "] " + preview(a.content());
                            case Message.ToolResult t -> (t.isError() ? "ToolErr   " : "ToolOk    ") + preview(t.content());
                            case Message.Summary s -> "Summary   " + preview(s.text());
                        };
                        System.out.println("  [" + i + "] " + label);
                    }
                }
                continue;
            }
            if (line.equals("/rewind") || line.startsWith("/rewind ")) {
                String arg = line.length() > "/rewind".length()
                        ? line.substring("/rewind".length()).trim()
                        : "";//  获取读到的数字
                int index;
                try {
                    index = Integer.parseInt(arg);
                } catch (NumberFormatException e) {
                    System.out.println("用法: /rewind <下标>（先用 /history 查看下标）");
                    continue;
                }
                List<Message> current = loop.messages();
                if (current.isEmpty()) {
                    System.out.println("(当前会话为空)");
                    continue;
                }
                if (index < 0 || index >= current.size()) {
                    System.out.println("下标越界: " + index + "（有效范围 0.." + (current.size() - 1) + "）");
                    continue;
                }
                Message target = current.get(index);
                boolean safeTarget = target instanceof Message.User
                        || (target instanceof Message.Assistant a && a.toolCalls().isEmpty());
                if (!safeTarget) {
                    System.out.println("只能回溯到 User 或无 toolCalls 的 Assistant 消息（避免拆散 tool_call/tool_result 配对）");
                    continue;
                }
                List<SessionTree.Node> nodes = new ArrayList<>(current.size());
                for (Message m : current) {
                    nodes.add(new SessionTree.Node(null, null, m));
                }
                List<Message> chain = SessionTree.activeChain(nodes, index);
                loop.replaceHistory(chain);
                String targetPreview = switch (target) {
                    case Message.User u -> "User " + preview(u.content());
                    case Message.Assistant a -> "Assistant " + preview(a.content());
                    default -> target.getClass().getSimpleName();
                };
                System.out.println("已回溯到 [" + index + "] " + targetPreview + "（当前共 " + chain.size() + " 条消息）");
                continue;
            }
            // 先把用户输入实时落盘（当前 LoopEvent 还没有 UserEntered 事件）
            safeAppend(store, new Message.User(line));
            System.out.print("agent> ");
            boolean[] needNewline = {false};
            boolean[] inReasoning = {false};
            Consumer<LoopEvent> onEvent = event -> {
                switch (event) {
                    case LoopEvent.ReasoningDelta e -> {
                        if (!inReasoning[0]) {
                            System.out.print("[思考] ");
                            inReasoning[0] = true;
                        }
                        System.out.print(e.text());
                        needNewline[0] = true;
                    }
                    case LoopEvent.TextDelta e -> {
                        if (inReasoning[0]) {
                            System.out.println();
                            System.out.print("agent> ");
                            inReasoning[0] = false;
                        }
                        System.out.print(e.text());
                        needNewline[0] = true;
                    }
                    case LoopEvent.Compacted e -> {
                        if (needNewline[0]) {
                            System.out.println();
                            needNewline[0] = false;
                        }
                        System.out.println("  == 压缩摘要 " + preview(e.summary().text()));
                        safeAppend(store, e.summary());
                    }
                    case LoopEvent.ModelCallFinished e -> safeAppend(store, e.message());
                    case LoopEvent.ToolCallStarted e -> {
                        if (needNewline[0]) {
                            System.out.println();
                            needNewline[0] = false;
                        }
                        System.out.println("  -> 调用 " + e.call().name() + " " + preview(e.call().arguments()));
                    }
                    case LoopEvent.ToolCallFinished e -> {
                        String label = e.result().isError() ? "  <- 错误 " : "  <- 结果 ";
                        System.out.println(label + preview(e.result().content()));
                        safeAppend(store, e.result());
                    }
                    case LoopEvent.Usage e -> {
                        if (needNewline[0]) {
                            System.out.println();
                            needNewline[0] = false;
                        }
                        System.out.println("  [usage] in=" + e.usage().promptTokens()
                                + " (cache " + e.usage().cacheHitPercent() + "%)"
                                + " out=" + e.usage().completionTokens());
                    }
                    case LoopEvent.GateInjected e -> {
                        if (needNewline[0]) {
                            System.out.println();
                            needNewline[0] = false;
                        }
                        System.out.println("  [stop gate] " + preview(e.note()));
                    }
                    case LoopEvent.LoopDetected e -> {
                        if (needNewline[0]) {
                            System.out.println();
                            needNewline[0] = false;
                        }
                        System.out.println("  [循环检测 #" + e.attempt() + "] " + e.kind() + ": " + e.evidence());
                    }
                    case LoopEvent.TurnStarted e -> {
                    }
                    case LoopEvent.TurnFinished e -> {
                    }
                }
            };
            Terminal terminal = loop.run(line, onEvent);
            if (needNewline[0]) {
                System.out.println();
            }
            if (terminal.reason() == Terminal.Reason.MAX_TURNS) {
                System.out.println("[提示] 本轮已达到最大轮数上限，可以继续输入指令。");
            } else if (terminal.reason() == Terminal.Reason.ABORTED) {
                System.out.println("[提示] 检测到重复死循环，已中止本轮。请换一种说法或给出更多线索。");
            }
        }
    }

    static String banner() {
        return "new-agent 0.1.0 on Java " + Runtime.version().feature();
    }

    private static boolean hasFlag(String[] args, String flag) {
        if (args == null) {
            return false;
        }
        for (String arg : args) {
            if (flag.equals(arg)) {
                return true;
            }
        }
        return false;
    }

    // 解析启动参数里的 --mode <plan|default|ask|auto>，缺省为 DEFAULT；未知值回落 DEFAULT（保守）
    private static PermissionMode parseMode(String[] args) {
        if (args == null) {
            return PermissionMode.DEFAULT;
        }
        for (int i = 0; i < args.length - 1; i++) {
            if ("--mode".equals(args[i])) {
                try {
                    return PermissionMode.valueOf(args[i + 1].toUpperCase());
                } catch (IllegalArgumentException e) {
                    System.out.println("[警告] 未知权限模式 " + args[i + 1] + "，使用 DEFAULT");
                    return PermissionMode.DEFAULT;
                }
            }
        }
        return PermissionMode.DEFAULT;
    }

    private static String systemPrompt(Path root) {
        return "You are a coding assistant working in the directory " + root + " on " + System.getProperty("os.name") + ". "
                + "Use read_file to read files and shell to run commands. "
                + "Inspect before answering; never claim something you did not verify. "
                + "Reply in the same language as the user."
                + ProjectContext.load(root)
                + SkillLoader.formatCatalog(SkillLoader.discover(root));
    }
    //把文本里面的换行符/r  /n 都换成都替换成空格‘ ’，避免输的行数特别多
    //如果长度超过 200 字符，就只保留前 200 个字符并在末尾加上 "..."；没超过就原样返回。
    private static String preview(String text) {
        String oneLine = text.replace('\r', ' ').replace('\n', ' ');
        return oneLine.length() <= PREVIEW_CHARS ? oneLine : oneLine.substring(0, PREVIEW_CHARS) + "...";
    }

    // 实时落盘辅助：Consumer<LoopEvent> 不能抛受检异常（IOException），所以在这里接住。
    // 写盘失败只打印警告、不打断正在进行中的对话。
    private static void safeAppend(SessionStore store, Message message) {
        try {
            store.append(message);
        } catch (java.io.IOException e) {
            System.err.println("[警告] 会话写入失败: " + e.getMessage());
        }
    }
}
