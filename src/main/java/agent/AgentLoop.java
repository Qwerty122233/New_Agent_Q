package agent;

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
        this.model = model;
        this.systemPrompt = systemPrompt;
        this.maxTurns = maxTurns;
        this.gate = gate;
        this.onText = onText;
        for (Tool tool : tools) {
            this.tools.put(tool.spec().name(), tool);
        }
        this.specs = tools.stream().map(Tool::spec).toList();
    }

    public List<Message> messages() {
        return List.copyOf(messages);
    }

    public String run(String userInput) throws Exception {
        messages.add(new Message.User(userInput));
        for (int turn = 1; turn <= maxTurns; turn++) {
            Message.Assistant assistant = model.complete(systemPrompt, messages, specs, onText);
            messages.add(assistant);
            if (assistant.toolCalls().isEmpty()) {
                return assistant.content();
            }
            for (ToolCall call : assistant.toolCalls()) {
                messages.add(new Message.ToolResult(call.id(), runTool(call)));
            }
        }
        throw new IllegalStateException("max turns exceeded");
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
