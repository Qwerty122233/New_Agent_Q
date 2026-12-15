package agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class AgentLoop {

    ModelClient model;  String systemPrompt;  int maxTurns;
    private final Map<String, Tool> tools = new LinkedHashMap<>();
    List<ToolSpec> specs;
    List<Message> messages = new ArrayList<>();

    public AgentLoop(ModelClient model, String systemPrompt, List<Tool> tools, int maxTurns) {
        this.model = model;
        this.systemPrompt = systemPrompt;
        this.maxTurns = maxTurns;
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
            Message.Assistant assistant = model.complete(systemPrompt, messages, specs);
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
        try {
            return tool.execute(call.arguments());
        } catch (Exception e) {
            return "error: " + e.getMessage();
        }
    }
}
