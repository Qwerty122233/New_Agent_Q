package agent.core;

import agent.model.ModelClient;
import agent.tool.Tool;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class AgentLoop {

    private final ModelClient model;
    private final String systemPrompt;
    private final int maxTurns;
    private final PermissionGate gate;
    private final java.util.function.Consumer<String> onText;
    private final Compactor compactor;
    private final Map<String, Tool> tools = new LinkedHashMap<>();
    private final List<ToolSpec> specs;
    private final List<Message> messages = new ArrayList<>();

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
        this.model = model;
        this.systemPrompt = systemPrompt;
        this.maxTurns = maxTurns;
        this.gate = gate;
        this.onText = onText;
        this.compactor = compactor;
        for (Tool tool : tools) {
            this.tools.put(tool.spec().name(), tool);
        }
        this.specs = tools.stream().map(Tool::spec).toList();
    }

    public List<Message> messages() {
        return List.copyOf(messages);
    }

    // 把一批历史消息塞回会话开头——resume（恢复上次会话）用。
    // 恢复后模型看到完整前文，"记得"上次聊过什么。
    public void restore(List<Message> history) {
        messages.addAll(history);
    }

    public String run(String userInput) throws Exception {
        messages.add(new Message.User(userInput));
        for (int turn = 1; turn <= maxTurns; turn++) {
            Message.Assistant assistant = model.complete(systemPrompt, projectMessages(), specs, onText);//进模型的是压缩之后的
            messages.add(assistant);//进账本的是完整消息
            if (assistant.toolCalls().isEmpty()) {
                return assistant.content();
            }
            for (ToolCall call : assistant.toolCalls()) {
                messages.add(new Message.ToolResult(call.id(), runTool(call)));
            }
        }
        throw new IllegalStateException("max turns exceeded");
    }

    // 发给模型的投影：配了压缩器就压缩副本，账本 messages 本体永远不动
    private List<Message> projectMessages() {
        return compactor == null ? messages : compactor.compact(messages);
    }

    private String runTool(ToolCall call) {
        Tool tool = tools.get(call.name());
        if (tool == null) {
            return "error: unknown tool " + call.name();
        }
        if (!gate.allow(tool, call)) {
            return "error: permission denied";
        }
        try {
            return tool.execute(call.arguments());
        } catch (Exception e) {
            return "error: " + e.getMessage();
        }
    }
}
