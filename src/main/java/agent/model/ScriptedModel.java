package agent.model;

import agent.core.Message;
import agent.core.ToolSpec;

import java.util.ArrayList;
import java.util.List;

public final class ScriptedModel implements ModelClient {

    private final List<Message.Assistant> script;
    private int next;
    private final List<List<Message>> received = new ArrayList<>();

    public ScriptedModel(List<Message.Assistant> script) {
        this.script = List.copyOf(script);
    }

    @Override
    public Message.Assistant complete(String systemPrompt, List<Message> messages, List<ToolSpec> tools) {
        received.add(new ArrayList<>(messages));
        if (next >= script.size()) {
            throw new IllegalStateException("script exhausted");
        }
        return script.get(next++);
    }

    public List<List<Message>> received() {
        return List.copyOf(received);
    }

    public int calls() {
        return next;
    }
}
