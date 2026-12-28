package agent.core;

import agent.model.ModelClient;
import agent.tool.Tool;
import agent.tool.ToolArgs;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

public final class AgentLoop {

    private final ModelClient model;
    private final String systemPrompt;
    private final int maxTurns;
    private final PermissionGate gate;
    private final java.util.function.Consumer<String> onText;
    private final Compactor compactor;
    private final Summarizer summarizer;      // null = 关闭事件式压缩
    private final int contextWindow;          // 模型上下文窗口（token）
    private final int reserveTokens;          // 触发线预留缓冲（token）
    private final int keepRecentTokens;       // 压缩时保留最近多少 token 的原文
    private final Map<String, Tool> tools = new LinkedHashMap<>();
    private final List<ToolSpec> specs;
    private static final int MAX_STOP_GATE_INSISTS = 2;

    private final List<Message> messages = new ArrayList<>();
    private final UsageCalibration calibration = new UsageCalibration();
    private StopGate stopGate;
    private CompactionEconomics economics;
    private int lastSavingPerRequest;

    public AgentLoop(ModelClient model, String systemPrompt, List<Tool> tools, int maxTurns) {
        this(model, systemPrompt, tools, maxTurns, (tool, call) -> true);
    }
    public AgentLoop(ModelClient model, String systemPrompt, List<Tool> tools, int maxTurns, PermissionGate gate) {
        this(model, systemPrompt, tools, maxTurns, gate, chunk -> {
        });
    }

    public AgentLoop(ModelClient model, String systemPrompt, List<Tool> tools, int maxTurns,
                     PermissionGate gate, java.util.function.Consumer<String> onText) {
        this(model, systemPrompt, tools, maxTurns, gate, onText, null);
    }

    public AgentLoop(ModelClient model, String systemPrompt, List<Tool> tools, int maxTurns,
                     PermissionGate gate, java.util.function.Consumer<String> onText, Compactor compactor) {
        this(model, systemPrompt, tools, maxTurns, gate, onText, compactor, null, 0, 0, 0);
    }

    // 完整构造：compactor 负责每轮的 L1/L3 保险；summarizer 负责事件式压缩（null 关闭）。
    // 后三个 int 是压缩配置：窗口、预留、保留预算。
    public AgentLoop(ModelClient model, String systemPrompt, List<Tool> tools, int maxTurns,
                     PermissionGate gate, java.util.function.Consumer<String> onText, Compactor compactor,
                     Summarizer summarizer, int contextWindow, int reserveTokens, int keepRecentTokens) {
        this.model = model;
        this.systemPrompt = systemPrompt;
        this.maxTurns = maxTurns;
        this.gate = gate;
        this.onText = onText;
        this.compactor = compactor;
        this.summarizer = summarizer;
        this.contextWindow = contextWindow;
        this.reserveTokens = reserveTokens;
        this.keepRecentTokens = keepRecentTokens;
        for (Tool tool : tools) {
            this.tools.put(tool.spec().name(), tool);
        }
        this.specs = tools.stream().map(Tool::spec).toList();
    }

    // 可选：挂接 ADR 0007 收尾守门员（如 TodoTool.stopGate()），null 表示不拦截
    public void setStopGate(StopGate stopGate) {
        this.stopGate = stopGate;
    }

    // 可选：挂接压缩经济学定价器（CompactionEconomics），null 表示仅按阈值触发
    public void setCompactionEconomics(CompactionEconomics economics) {
        this.economics = economics;
    }

    public double calibrationRatio() {
        return calibration.ratio();
    }

    public List<Message> messages() {
        return List.copyOf(messages);
    }

    // 把一批历史消息塞回会话开头——resume（恢复上次会话）用。
    // 恢复后模型看到完整前文，"记得"上次聊过什么。
    public void restore(List<Message> history) {
        messages.addAll(history);
    }

    // 供 /rewind 切换分支使用：清空内存里的 messages 列表，再填入目标分支的 history（不删除磁盘上的 session.jsonl）。
    public void replaceHistory(List<Message> history) {
        messages.clear();
        if (history != null) {
            messages.addAll(history);
        }
    }

    // 老签名保留，给 Main 和旧测试用：薄包装，不发事件；轮数用完时仍按老契约抛异常。
    public String run(String userInput) throws Exception {
        Terminal terminal = run(userInput, e -> {
        });
        if (terminal.reason() == Terminal.Reason.MAX_TURNS) {
            throw new IllegalStateException("max turns exceeded");
        }
        return terminal.finalMessage().content();
    }

    // 事件化入口：每发生一件事就通过 onEvent 推出去，结束时返回 Terminal（正常终止不抛异常）。
    public Terminal run(String userInput, java.util.function.Consumer<LoopEvent> onEvent) throws Exception {
        java.util.function.Consumer<LoopEvent> emit = onEvent == null ? e -> {
        } : onEvent;
        messages.add(new Message.User(userInput));
        LoopSafety safety = new LoopSafety();
        int loopWarnings = 0;
        int stopGateInsists = 0;
        Message.Assistant last = null;
        for (int turn = 1; turn <= maxTurns; turn++) {
            emit.accept(new LoopEvent.TurnStarted(turn));                       //一个轮次开始
            final int t = turn;
            // 文本回调：老的 onText 照常调用，同时发 TextDelta；空片段不发事件，避免噪音
            java.util.function.Consumer<String> textSink = chunk -> {
                onText.accept(chunk);
                if (chunk != null && !chunk.isEmpty()) {
                    emit.accept(new LoopEvent.TextDelta(t, chunk));            //模型吐出的文本
                }
            };
            List<Message> projected = projectMessages(turn, emit);
            int estimatedPromptTokens = TokenCounter.estimateTokens(projected);
            Message.Assistant assistant = model.complete(
                    systemPrompt,
                    projected,
                    specs,
                    textSink,
                    usage -> {
                        if (usage != null) {//大模型传进来用了多少token:  usage.promptTokens()
                            calibration.observe(estimatedPromptTokens, usage.promptTokens());
                            emit.accept(new LoopEvent.Usage(t, usage));
                        }
                    },
                    reasoning -> {
                        if (reasoning != null && !reasoning.isEmpty()) {
                            emit.accept(new LoopEvent.ReasoningDelta(t, reasoning));
                        }
                    });//进模型的是压缩之后的
            messages.add(assistant);//进账本的是完整消息
            if (economics != null) {
                economics.recordRequestServed(lastSavingPerRequest);
            }
            last = assistant;
            emit.accept(new LoopEvent.ModelCallFinished(turn, assistant));        //模型调用结束
            if (assistant.toolCalls().isEmpty()) {
                if (stopGate != null && stopGateInsists < MAX_STOP_GATE_INSISTS) {
                    var nudge = stopGate.check();
                    if (nudge.isPresent()) {
                        stopGateInsists++;
                        emit.accept(new LoopEvent.GateInjected(turn, nudge.get()));
                        messages.add(new Message.User("[system note] " + nudge.get()));
                        emit.accept(new LoopEvent.TurnFinished(turn, 0));
                        continue;
                    }
                }
                emit.accept(new LoopEvent.TurnFinished(turn, 0));     //一轮结束  工具都调用完了
                return new Terminal(Terminal.Reason.COMPLETED, assistant);
            }
            executeBatch(turn, assistant.toolCalls(), emit, safety);
            var verdict = safety.detect();
            if (verdict.isPresent()) {
                LoopSafety.Verdict v = verdict.get();
                loopWarnings++;
                emit.accept(new LoopEvent.LoopDetected(turn, v.kind(), v.evidence(), loopWarnings));
                if (loopWarnings >= 2) {
                    emit.accept(new LoopEvent.TurnFinished(turn, assistant.toolCalls().size()));
                    return new Terminal(Terminal.Reason.ABORTED, assistant);
                }
                safety.reset();
                messages.add(new Message.User("[system note] Possible loop detected ("
                        + v.kind() + ": " + v.evidence()
                        + "). Change approach or ask the user for clarification."));
            }
            emit.accept(new LoopEvent.TurnFinished(turn, assistant.toolCalls().size())); //一轮调用结束
        }
        return new Terminal(Terminal.Reason.MAX_TURNS, last);
    }

    // 发给模型的投影。两层压缩协作：
    //   事件式（新）：超阈值时往账本追加一条 Summary——一次性事件，持久化、resume 后不重演
    //   Compactor（旧）：每轮对投影做 L1/L3——无状态保险，账本不动
    // 账本 messages 本体只增不减（Summary 也是"增"）。
    private List<Message> projectMessages(int turn, java.util.function.Consumer<LoopEvent> emit) {
        List<Message> projection = baseProjection();
        int calibrated = calibration.calibrate(TokenCounter.estimateTokens(projection));
        if (summarizer == null
                || !TokenCounter.shouldCompact(calibrated, contextWindow, reserveTokens)) {//如果不用压缩就不压
            return projection;
        }
        tryCompact(projection, calibrated, turn, emit);
        return baseProjection();
    }

    // 账本 → 投影，再过旧压缩器的 L1/L3 保险。压缩事件前后各算一次，所以单独抽出来。
    private List<Message> baseProjection() {
        List<Message> projection = ContextProjector.project(messages);
        return compactor == null ? projection : compactor.compact(projection);
    }

    // 尝试执行一次压缩事件：选切口 → 摘要 → 往账本追加 Summary。
    // 任何一步不行就静默放弃（本轮用未压缩的投影），绝不搞崩主流程。
    private void tryCompact(List<Message> projection, int calibratedTotal, int turn, java.util.function.Consumer<LoopEvent> emit) {
        int cut = CutPointFinder.findKeptStart(projection, keepRecentTokens);//最接近原文保留多少条？
        if (cut <= 0) {
            return;
        }
        List<Message> span = projection.subList(0, cut);
        int spanTokens = TokenCounter.estimateTokens(span);
        if (economics != null) {
            int remainingTurns = Math.max(1, maxTurns - turn + 1);
            CompactionEconomics.Decision decision = economics.decide(
                    calibratedTotal, contextWindow, spanTokens, remainingTurns);
            if (!decision.compact()) {
                return;
            }
        }
        String text;
        try {
            text = summarizer.summarize(span);
        } catch (Exception e) {
            return;
        }
        int summaryTokens = TokenCounter.estimateTokens(new Message.User(text));
        if (!SummaryGuard.isWorthCompacting(spanTokens, summaryTokens)) {
            return;
        }
        int keepLast = countLedgerKeepLast(projection.size() - cut);
        Message.Summary summary = new Message.Summary(text, keepLast);
        messages.add(summary);
        if (economics != null) {
            int survivingPrefix = Math.max(0, calibratedTotal - spanTokens + summaryTokens);
            economics.recordCompacted(survivingPrefix);
            lastSavingPerRequest = Math.max(0, spanTokens - summaryTokens);
        }
        emit.accept(new LoopEvent.Compacted(turn, summary));
    }

    // 把"投影里保留的消息条数 n"换算成"账本的 keepLast"。
    // 保留段在账本里可能夹着旧 Summary 记录（占位但不算内容），
    // 所以从账本尾部往回走，数够 n 条非 Summary 消息为止，
    // 走过的步数（含 Summary 占位）才是 keepLast。
    private int countLedgerKeepLast(int n) {
        int i = messages.size() - 1;
        int seen = 0;
        while (i >= 0) {
            if (!(messages.get(i) instanceof Message.Summary)) {
                seen++;
            }
            if (seen == n) {
                break;
            }
            i--;
        }
        return messages.size() - i;
    }

    // 批次执行：>=2 个工具且全部只读时并发跑，否则整批串行跑（参考 wudao loop.ts）。
    // 只有工具执行本身并发；messages.add 和 emit 始终留在主线程，并严格按原顺序写回。
    private void executeBatch(int turn, List<ToolCall> calls,
                              java.util.function.Consumer<LoopEvent> emit,
                              LoopSafety safety) {
        boolean allReadOnly = calls.size() > 1 && calls.stream().allMatch(call -> {
            Tool tool = tools.get(call.name());
            return tool != null && tool.readOnly();
        });
        if (!allReadOnly) {
            for (ToolCall call : calls) {
                emit.accept(new LoopEvent.ToolCallStarted(turn, call));
                Message.ToolResult result = runTool(call);
                messages.add(result);
                safety.record(call, result.isError());
                emit.accept(new LoopEvent.ToolCallFinished(turn, call, result));
            }
            return;
        }
        List<CompletableFuture<Message.ToolResult>> futures = new ArrayList<>(calls.size());
        //先让它们都循环开始
        for (ToolCall call : calls) {
            emit.accept(new LoopEvent.ToolCallStarted(turn, call));
            futures.add(CompletableFuture.supplyAsync(() -> runTool(call)));
        }
        //再让它们都循环结束
        for (int i = 0; i < calls.size(); i++) {
            ToolCall call = calls.get(i);
            Message.ToolResult result = futures.get(i).join();
            messages.add(result);
            safety.record(call, result.isError());
            emit.accept(new LoopEvent.ToolCallFinished(turn, call, result));
        }
    }

    private Message.ToolResult runTool(ToolCall call) {
        Tool tool = tools.get(call.name());
        if (tool == null) {
            return new Message.ToolResult(call.id(),
                    "error: unknown tool " + call.name() + ToolArgs.didYouMean(call.name(), tools.keySet()), true);
        }
        // 参数校验放在权限检查之前：连必填字段都缺的无效调用，没必要打扰用户确认
        String invalid = ToolArgs.validate(tool.spec(), call.arguments());
        if (invalid != null) {
            return new Message.ToolResult(call.id(), "error: " + invalid, true);
        }
        if (!gate.allow(tool, call)) {
            return new Message.ToolResult(call.id(), "error: permission denied", true);
        }
        try {
            return new Message.ToolResult(call.id(), tool.execute(call.arguments()), false);
        } catch (Exception e) {
            return new Message.ToolResult(call.id(), "error: " + e.getMessage(), true);
        }
    }
}
