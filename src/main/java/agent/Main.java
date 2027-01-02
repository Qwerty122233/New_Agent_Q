package agent;

import agent.core.AgentLoop;
import agent.core.CompactionEconomics;
import agent.core.Compactor;
import agent.core.HookRunner;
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
import agent.core.TaskScheduler;
import agent.core.Terminal;
import agent.core.WorkflowRunner;
import agent.model.DeepSeekClient;
import agent.model.ModelClient;
import agent.model.ModelFallback;
import agent.model.ModelProvider;
import agent.store.SessionRepair;
import agent.store.SessionStore;
import agent.tool.*;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
        //------------ModelProvider 接线----------------------------------
        try {
            ModelFallback.ReasoningReplayPolicy replayPolicy = parseReplayPolicy(
                    DeepSeekClient.readSetting("AGENT_REASONING_REPLAY"));//replayPolicy是 要不要把上一轮思考链reasoning_content回放给模型
            String providerName = DeepSeekClient.readSetting("AGENT_PROVIDER");//读主模型用哪家厂商（如deepseek/openai)
            ModelProvider.Spec primarySpec = ModelProvider.resolveSpec(providerName);
            ModelClient primary = ModelProvider.createFromEnv(replayPolicy);//真正创建主模型客户端对象
            String fallbackProvider = DeepSeekClient.readSetting("AGENT_FALLBACK_PROVIDER");//读“备用模型”用哪家厂商？
            String fallbackName = DeepSeekClient.readSetting("AGENT_FALLBACK_MODEL");//读取你是否配置了“备用模型”的名字
            if ((fallbackName != null && !fallbackName.isBlank())
                    || (fallbackProvider != null && !fallbackProvider.isBlank())) {
                //用同一份 AGENT_API_KEY（或独立的 AGENT_FALLBACK_API_KEY），创建备用模型（支持跨厂商兜底）
                String fbProvider = (fallbackProvider == null || fallbackProvider.isBlank())
                        ? primarySpec.name()
                        : fallbackProvider;
                String fbKey = DeepSeekClient.readSetting("AGENT_FALLBACK_API_KEY");
                if (fbKey == null || fbKey.isBlank()) {
                    fbKey = DeepSeekClient.readSetting("AGENT_API_KEY");
                }
                String fbBaseUrl = DeepSeekClient.readSetting("AGENT_FALLBACK_BASE_URL");
                ModelClient fallback = ModelProvider.create(fbProvider, fbKey, fbBaseUrl, fallbackName, replayPolicy);
                model = new ModelFallback(List.of(primary, fallback), replayPolicy);
                System.out.println("备用模型已启用: " + fbProvider + " / " + (fallbackName == null ? "默认" : fallbackName));
            } else {
                model = primary;
            }
            if (!"deepseek".equals(primarySpec.name())) {
                System.out.println("模型厂商: " + primarySpec.name());
            }
            if (replayPolicy != ModelFallback.ReasoningReplayPolicy.NEVER) {
                System.out.println("reasoning 回放策略: " + replayPolicy);
            }
        } catch (IllegalStateException e) {
            System.out.println("错误: " + e.getMessage() + "。请在 .env 里写 AGENT_API_KEY=sk-...");
            System.exit(1);
            return;
        }
        //------------ModelProvider 接线------------
        Path root = Path.of("").toAbsolutePath();
//------------------------------workflow模式 ---------------------------
        if (hasFlag(args, "--workflow")) {
            Path journalFile = Path.of("workflow.jsonl");
            List<WorkflowRunner.Step> steps = List.of(
                    new WorkflowRunner.Step("列出当前项目有哪些核心模块，简短回答。"),
                    new WorkflowRunner.Step("用一句话概括 AgentLoop 的职责。"),
                    new WorkflowRunner.Step("用一句话给出这个项目的架构特点。")
            );
            System.out.println("工作流模式启动（日志: " + journalFile + "）");
            WorkflowRunner runner = WorkflowRunner.fromFile(model, journalFile);
            List<String> outputs = runner.run(steps);
            for (int i = 0; i < outputs.size(); i++) {
                System.out.println("[step " + i + "] " + outputs.get(i));
            }
            return;
        }
        List<Tool> baseTools = List.of(new ReadFileTool(root), new WriteFileTool(root), new EditTool(root), new GlobTool(root), new GrepTool(root), new ShellTool(root, Duration.ofSeconds(30)));
        TodoTool todoTool = new TodoTool();
        List<Tool> tools = new ArrayList<>(baseTools);
        tools.add(todoTool);
        tools.add(new TaskTool(model, baseTools, 8));
        //-----------------持久后台Shell---------
        PersistentShellManager bgShellManager = new PersistentShellManager(root);//在后台创建一个Shell会话管理器，所有通过它启动的命令都会以root作为工作目录
        tools.add(new BgShellTool(bgShellManager));//把管理器包装成大模型可见的工具bg_shell  然后AgentLoop和大模型就能调用它来启停和查看后台任务
        Runtime.getRuntime().addShutdownHook(new Thread(bgShellManager::close, "bg-shell-shutdown"));//退出钩子强杀所有未结束进程
        //-----------------持久后台Shell---------

        PermissionMode mode = parseMode(args); //启动模式  主要是用来询问怎么使用工具的
        String printPrompt = parsePrintPrompt(args);
        boolean headless = printPrompt != null;
        boolean sidecarEnabled = hasFlag(args, "--sidecar");//检查这次工具调用本事是不是危险的
        //-----------------main接入hook
        boolean hooksEnabled = hasFlag(args, "--hooks");
        AtomicInteger hookToolCount = new AtomicInteger();
        HookRunner hookRunner = hooksEnabled
                ? new HookRunner(List.of(
                        new HookRunner.Hook("count-tools", HookRunner.Event.BEFORE_TOOL, ctx -> {
                            hookToolCount.incrementAndGet();
                            System.out.println("  [hook before_tool] " + ctx.toolName());
                        }),
                        new HookRunner.Hook("session-summary", HookRunner.Event.SESSION_END, ctx ->
                                System.out.println("[hook session_end] 本次会话共调用工具 " + hookToolCount.get() + " 次"))
                ), System.out::println)
                : new HookRunner(List.of(), System.out::println);
        Consumer<LoopEvent> hookEventConsumer = hookRunner.asEventConsumer();
        if (hooksEnabled) {
            System.out.println("fail-open Hooks 已启用");
        }
        //-----------------main接入hook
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
        //-----------------定时调度 /loop：单线程读取 stdin 到队列，避免阻塞定时任务注入并防止并发抢读 System.in
        BlockingQueue<Optional<String>> inputQueue = new LinkedBlockingQueue<>();
        if (!headless) {
            Thread stdinReader = new Thread(() -> {
                try {
                    String read;
                    while ((read = in.readLine()) != null) {
                        inputQueue.put(Optional.of(read));
                    }
                } catch (Exception ignored) {
                } finally {
                    inputQueue.offer(Optional.empty());
                }
            }, "stdin-reader");
            stdinReader.setDaemon(true);
            stdinReader.start();
        }
        //-----------------定时调度 /loop
        //gate的值在后面传进去
        PermissionGate gate = (tool, call) -> switch (policy.decide(tool, call)) {
            case PermissionDecision.Allow ignored -> {
                if (auditor != null && !tool.readOnly()) {
                    SidecarAuditor.Risk risk = auditor.assess(call);
                    if (risk == SidecarAuditor.Risk.HIGH) {
                        if (headless) {
                            System.out.println("  [安全审计 HIGH] 拒绝执行 " + call.name() + " (headless 模式不支持交互确认)");
                            yield false;
                        }
                        //-----------------定时调度 /loop：改为从统一 inputQueue 读取确认，避免与 stdinReader 线程抢读 System.in
                        System.out.print("  [安全审计 HIGH] 允许执行 " + call.name() + " " + call.arguments() + " ? [y/n] ");
                        yield "y".equalsIgnoreCase(takeLine(inputQueue));
                        //-----------------定时调度 /loop
                    }
                }
                yield true;
            }
            case PermissionDecision.Deny d -> {
                System.out.println("  [拒绝] " + call.name() + " (" + d.reason() + ")");
                yield false;
            }
            case PermissionDecision.Ask a -> {
                if (headless) {
                    System.out.println("  [拒绝] " + call.name() + " (headless 模式不支持交互确认: " + a.reason() + ")");
                    yield false;
                }
                //-----------------定时调度 /loop：改为从统一 inputQueue 读取确认，避免与 stdinReader 线程抢读 System.in
                System.out.print("允许执行 " + call.name() + " " + call.arguments() + " (" + a.reason() + ") ? [y/n] ");
                yield "y".equalsIgnoreCase(takeLine(inputQueue));
                //-----------------定时调度 /loop
            }
        };

        // 摘要器：目前和对话共用同一个模型；以后可以换成更便宜的 ModelClient
        Summarizer summarizer = new Summarizer(model);

        // Compactor 保留：L1 每轮截断，L3 是摘要连续失败时的兜底
        AgentLoop loop = new AgentLoop(model, systemPrompt(root), tools, MAX_TURNS, gate, chunk -> {},
                new Compactor(4000, 30), summarizer, CONTEXT_WINDOW, RESERVE_TOKENS, KEEP_RECENT_TOKENS);
        loop.setStopGate(todoTool.stopGate());
        loop.setCompactionEconomics(new CompactionEconomics());

        //-------------单次执行模式-------------
        if (headless) {
            if (printPrompt.isBlank()) {
                System.out.println("用法: --print \"<你的问题>\"");
                System.exit(1);
                return;
            }
            boolean[] needNewline = {false};
            boolean[] inReasoning = {false};
            Terminal terminal = loop.run(printPrompt, event -> {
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
                            inReasoning[0] = false;
                        }
                        System.out.print(e.text());
                        needNewline[0] = true;
                    }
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
                    }
                    case LoopEvent.LoopDetected e -> {
                        if (needNewline[0]) {
                            System.out.println();
                            needNewline[0] = false;
                        }
                        System.out.println("  [循环检测 #" + e.attempt() + "] " + e.kind() + ": " + e.evidence());
                    }
                    default -> {
                    }
                }
            });
            if (needNewline[0]) {
                System.out.println();
            }
            if (terminal.reason() == Terminal.Reason.MAX_TURNS) {
                System.out.println("[提示] 本轮已达到最大轮数上限。");
            } else if (terminal.reason() == Terminal.Reason.ABORTED) {
                System.out.println("[提示] 检测到重复死循环，已中止本轮。");
            }
            return;
        }
        //-------------单次执行模式-------------

        SessionStore store = new SessionStore(Path.of("session.jsonl"));//在指定文件下面存档
        List<SessionTree.Node> treeNodes = new ArrayList<>(store.loadNodes());
        List<Integer> activeNodeIndices = new ArrayList<>();
        String[] activeUuid = {null};
        if (!treeNodes.isEmpty()) {
            // 方案 A：重启默认以文件最后一条记录为活跃叶子节点，沿 parentUuid 回溯恢复当前分支
            int tipIndex = treeNodes.size() - 1;
            activeNodeIndices.addAll(activeChainIndices(treeNodes, tipIndex));
            activeUuid[0] = treeNodes.get(tipIndex).key();//下一条信息挂
            List<Message> activeMessages = SessionTree.activeChain(treeNodes, tipIndex);
            List<Message> history = SessionRepair.repairOrphanedToolCalls(activeMessages);//加载并修复悬空 tool_call
            //history就是所有需要的历史内容
            if (!history.isEmpty()) {
                loop.restore(history);//把当前分支历史塞进AgentLoop的消息列表，模型下次调用就能看到前文
                System.out.println("已恢复上次会话（" + history.size() + " 条消息）");
            }
        }

        //-----------------定时调度 /loop：初始化调度器与待执行任务队列
        ConcurrentLinkedQueue<String> scheduledQueue = new ConcurrentLinkedQueue<>();
        TaskScheduler scheduler = new TaskScheduler(prompt -> {
            scheduledQueue.add(prompt);
            System.out.println();
            System.out.println("[loop 入队] " + preview(prompt));
        });
        //-----------------定时调度 /loop

        System.out.println("输入 exit 退出（支持 /history、/rewind、/loop、/loops、/unloop）");

        try {
            boolean needPrompt = true;
            while (true) {
                if (needPrompt) {
                    System.out.print("you> ");
                    System.out.flush();
                    needPrompt = false;
                }
                //-----------------定时调度 /loop：空闲时优先取出已到期的定时任务并执行一轮
                String scheduledPrompt = scheduledQueue.poll();
                String line;
                if (scheduledPrompt != null) {
                    System.out.println();
                    System.out.println("[loop 执行] " + preview(scheduledPrompt));
                    runTurn(loop, store, treeNodes, activeNodeIndices, activeUuid, hookEventConsumer, scheduledPrompt);
                    needPrompt = true;
                    continue;
                }
                //Optional<T> 是 Java 自带的一个“装单个值的容器盒子”，用来表示 “这里可能有值，也可能没有值”：
                Optional<String> nextInput = inputQueue.poll(100, TimeUnit.MILLISECONDS);
                if (nextInput == null) {
                    continue;
                }
                if (nextInput.isEmpty()) {
                    break;
                }
                line = nextInput.get();
                //-----------------定时调度 /loop
                needPrompt = true;
                if (line.equals("exit")) break;
                if (line.isBlank()) continue;
                //-----------------定时调度 /loop：REPL 命令 /loop、/loops、/unloop
                if (line.equals("/loop") || line.startsWith("/loop ")) {
                    String arg = line.length() > "/loop".length()
                            ? line.substring("/loop".length()).trim()
                            : "";
                    int sp = arg.indexOf(' ');
                    if (sp <= 0) {
                        System.out.println("用法: /loop <周期> <任务内容>（示例: /loop 30s 检查项目状态）");
                        continue;
                    }
                    String rawInterval = arg.substring(0, sp).trim();
                    String taskPrompt = arg.substring(sp + 1).trim();
                    try {
                        Duration interval = TaskScheduler.parseInterval(rawInterval);
                        TaskScheduler.Job job = scheduler.schedule(interval, taskPrompt);
                        System.out.println("已创建定时任务 " + job.id() + "（每 " + rawInterval + "）: " + preview(job.prompt()));
                    } catch (IllegalArgumentException e) {
                        System.out.println("[loop] " + e.getMessage());
                    }
                    continue;
                }
                //只查看任务清单
                if (line.equals("/loops")) {
                    List<TaskScheduler.Job> jobs = scheduler.list();
                    if (jobs.isEmpty()) {
                        System.out.println("(当前没有定时任务)");
                    } else {
                        for (TaskScheduler.Job job : jobs) {
                            System.out.println("  " + job.id()
                                    + " [every " + formatDuration(job.interval())
                                    + ", runs=" + job.runCount() + "] "
                                    + preview(job.prompt()));
                        }
                    }
                    continue;
                }
                //取消某个定时任务
                if (line.equals("/unloop") || line.startsWith("/unloop ")) {
                    String target = line.length() > "/unloop".length()
                            ? line.substring("/unloop".length()).trim()
                            : "";
                    if (target.isEmpty()) {
                        System.out.println("用法: /unloop <job-id|all>");
                    } else if ("all".equalsIgnoreCase(target)) {
                        int removed = scheduler.cancelAll();
                        System.out.println("已取消 " + removed + " 个定时任务");
                    } else if (scheduler.cancel(target)) {
                        System.out.println("已取消定时任务 " + target);
                    } else {
                        System.out.println("未找到定时任务: " + target);
                    }
                    continue;
                }
                //-----------------定时调度 /loop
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
                //------------------------------------- rewind 部分--------------------------------------------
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
                    List<Message> chain;
                    //activeNodeIndices 负责把 /history 里看到的下标，精准翻译成 treeNodes 里的真实下标。
                    if (activeNodeIndices.size() == current.size()) {
                        int tipTreeIndex = activeNodeIndices.get(index);
                        List<Integer> nextIndices = activeChainIndices(treeNodes, tipTreeIndex);
                        activeNodeIndices.clear();
                        activeNodeIndices.addAll(nextIndices);
                        activeUuid[0] = treeNodes.get(tipTreeIndex).key();
                        chain = SessionTree.activeChain(treeNodes, tipTreeIndex);
                    } else {
                        List<SessionTree.Node> nodes = new ArrayList<>(current.size());
                        for (Message m : current) {
                            nodes.add(new SessionTree.Node(null, null, m));
                        }
                        chain = SessionTree.activeChain(nodes, index);
                        activeUuid[0] = SessionTree.fingerprint(target);
                    }
                    loop.replaceHistory(chain);
                    String targetPreview = switch (target) {
                        case Message.User u -> "User " + preview(u.content());
                        case Message.Assistant a -> "Assistant " + preview(a.content());
                        default -> target.getClass().getSimpleName();
                    };
                    System.out.println("已回溯到 [" + index + "] " + targetPreview + "（当前共 " + chain.size() + " 条消息）");
                    continue;
                }
                //---------------------------------------------------------------------------------------------
                runTurn(loop, store, treeNodes, activeNodeIndices, activeUuid, hookEventConsumer, line);
            }
        } finally {
            //-----------------定时调度 /loop：退出 REPL 时确保关闭后台调度线程
            scheduler.close();
            //-----------------定时调度 /loop
            //-----------------持久后台Shell---------
            bgShellManager.close();
            //-----------------持久后台Shell---------
        }
        //-----------------main接入hook
        hookRunner.fire(HookRunner.Event.SESSION_END, HookRunner.Context.ofSessionEnd("exit"));
        //-----------------main接入hook
    }

    //-----------------定时调度 /loop：从原 while 循环中抽出的单轮执行逻辑，供用户输入和定时任务共用
    private static void runTurn(AgentLoop loop,
                                SessionStore store,
                                List<SessionTree.Node> treeNodes,
                                List<Integer> activeNodeIndices,
                                String[] activeUuid,
                                Consumer<LoopEvent> hookEventConsumer,
                                String line) throws Exception {
        // 先把用户输入实时落盘（当前 LoopEvent 还没有 UserEntered 事件）
        safeAppendNode(store, treeNodes, activeNodeIndices, activeUuid, new Message.User(line));
        System.out.print("agent> ");
        boolean[] needNewline = {false};//光标现在是不是停在流式文字末尾、还没换行
        boolean[] inReasoning = {false};//现在是不是正在打印模型的思考过程
        Consumer<LoopEvent> onEvent = event -> {
            //-----------------main接入hook
            hookEventConsumer.accept(event);
            //-----------------main接入hook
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
                    safeAppendNode(store, treeNodes, activeNodeIndices, activeUuid, e.summary());
                }
                case LoopEvent.ModelCallFinished e -> safeAppendNode(store, treeNodes, activeNodeIndices, activeUuid, e.message());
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
                    safeAppendNode(store, treeNodes, activeNodeIndices, activeUuid, e.result());
                }
                case LoopEvent.Usage e -> {
                    if (needNewline[0]) {
                        System.out.println();
                        needNewline[0] = false;
                    }
                    System.out.println("  [usage] in=" + e.usage().promptTokens()
                            + " (cache " + e.usage().cacheHitPercent() + "%)"
                            + " out=" + e.usage().completionTokens());
                    safeAppendUsage(Path.of("usage.jsonl"), e.usage());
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

    //-----------------定时调度 /loop：辅助方法（从队列读一行、格式化周期显示）
    private static String takeLine(BlockingQueue<Optional<String>> inputQueue) {
        try {
            return inputQueue.take().orElse("");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        }
    }
    //把 Java 的 Duration 时间间隔对象，重新格式化成人类好读的简写字符串（给 /loop 创建成功提示和 /loops 列表展示用）。
    private static String formatDuration(Duration d) {
        long seconds = d.toSeconds();
        if (seconds % 86_400 == 0) return (seconds / 86_400) + "d";
        if (seconds % 3_600 == 0) return (seconds / 3_600) + "h";
        if (seconds % 60 == 0) return (seconds / 60) + "m";
        return seconds + "s";
    }
    //-----------------定时调度 /loop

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

    // 解析 .env / 环境变量 AGENT_REASONING_REPLAY（默认 NEVER，未知值保守回落 NEVER）
    //
    private static ModelFallback.ReasoningReplayPolicy parseReplayPolicy(String raw) {
        if (raw == null || raw.isBlank()) {
            return ModelFallback.ReasoningReplayPolicy.NEVER;
        }
        try {
            return ModelFallback.ReasoningReplayPolicy.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            System.out.println("[警告] 未知 AGENT_REASONING_REPLAY=" + raw + "，使用 NEVER");
            return ModelFallback.ReasoningReplayPolicy.NEVER;
        }
    }

    // 解析单次执行模式参数：--print "<prompt>" 或 -p "<prompt>"；未传返回 null，传了但缺值返回空串。
    static String parsePrintPrompt(String[] args) {
        if (args == null) {
            return null;
        }
        for (int i = 0; i < args.length; i++) {
            if ("--print".equals(args[i]) || "-p".equals(args[i])) {
                return (i + 1 < args.length) ? args[i + 1] : "";
            }
        }
        return null;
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

    // 从指定叶子下标沿着 SessionTree.parentIndex 回溯到根，返回正序的树节点下标链。
    private static List<Integer> activeChainIndices(List<SessionTree.Node> nodes, int tipIndex) {
        if (nodes == null || nodes.isEmpty() || tipIndex < 0 || tipIndex >= nodes.size()) {
            return List.of();
        }
        List<Integer> reversed = new ArrayList<>();
        int cur = tipIndex;
        while (cur >= 0) {
            reversed.add(cur);
            cur = SessionTree.parentIndex(nodes, cur);
        }
        java.util.Collections.reverse(reversed);
        return reversed;
    }

    // 实时落盘树节点：为新消息生成唯一 uuid，挂到 activeUuid 之下，使 /rewind 后继续聊天能形成真正的持久化分叉。
    private static void safeAppendNode(SessionStore store,
                                       List<SessionTree.Node> treeNodes,
                                       List<Integer> activeNodeIndices,
                                       String[] activeUuid,
                                       Message message) {
        String uuid = UUID.randomUUID().toString();
        SessionTree.Node node = new SessionTree.Node(uuid, activeUuid[0], message);
        treeNodes.add(node);
        activeNodeIndices.add(treeNodes.size() - 1);
        activeUuid[0] = uuid;
        try {
            store.appendNode(node);
        } catch (java.io.IOException e) {
            System.err.println("[警告] 会话写入失败: " + e.getMessage());
        }
    }

    // 实时落盘 token 用量到本地 usage.jsonl，方便统计每次/每周消耗；写盘失败只打印警告。
    private static void safeAppendUsage(Path file, agent.core.ModelUsage usage) {
        String line = "{\"ts\":\"" + java.time.Instant.now()
                + "\",\"promptTokens\":" + usage.promptTokens()
                + ",\"completionTokens\":" + usage.completionTokens()
                + ",\"cacheHitTokens\":" + usage.cacheHitTokens()
                + "}\n";
        try {
            java.nio.file.Files.writeString(file, line,
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (java.io.IOException e) {
            System.err.println("[警告] 用量写入失败: " + e.getMessage());
        }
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
