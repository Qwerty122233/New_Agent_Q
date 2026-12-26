package agent.tool;

import agent.core.StopGate;
import agent.core.ToolSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

// 任务清单工具（todo_write），并自带 ADR 0007 的 StopGate 视图。
// 只要还有未完成的 todo（pending / in_progress），StopGate 就会拦住模型不让它提前交差。
public final class TodoTool implements Tool {

    private static final ObjectMapper JSON = new ObjectMapper();

    public record Item(String id, String content, String status) {
        public boolean isCompleted() {
            return "completed".equalsIgnoreCase(status);
        }
    }

    private final List<Item> items = new ArrayList<>();

    @Override
    public ToolSpec spec() {
        return new ToolSpec(
                "todo_write",
                "Replace the current task checklist. Each item has id, content, and status (pending | in_progress | completed).",
                """
                {"type":"object","properties":{"items":{"type":"array","description":"full list of todo items"}},"required":["items"]}
                """
        );
    }

    @Override
    public String execute(String argumentsJson) throws Exception {
        JsonNode args = JSON.readTree(argumentsJson);
        JsonNode arr = args.path("items");
        if (!arr.isArray()) {
            throw new IllegalArgumentException("items must be an array");
        }
        List<Item> next = new ArrayList<>();
        for (JsonNode node : arr) {
            String id = node.path("id").asText("").trim();
            String content = node.path("content").asText("").trim();
            String status = node.path("status").asText("pending").trim();
            if (content.isEmpty()) {
                throw new IllegalArgumentException("each todo item requires content");
            }
            next.add(new Item(id.isEmpty() ? String.valueOf(next.size() + 1) : id, content, status));
        }
        items.clear();
        items.addAll(next);
        long done = items.stream().filter(Item::isCompleted).count();
        return "updated todo list: " + done + "/" + items.size() + " completed";
    }

    public List<Item> items() {
        return List.copyOf(items);
    }

    // ADR 0007：提供给 AgentLoop 的收尾守门员。还有未完成项就返回提醒文本。
    public StopGate stopGate() {
        return () -> {
            List<Item> remaining = items.stream()
                    .filter(item -> !item.isCompleted())
                    .toList();
            if (remaining.isEmpty()) {
                return Optional.empty();
            }
            StringBuilder sb = new StringBuilder("You still have incomplete todo items:\n");
            for (Item item : remaining) {
                sb.append("- [").append(item.status()).append("] ").append(item.content()).append('\n');
            }
            sb.append("Finish them or update their status to completed before stopping.");
            return Optional.of(sb.toString());
        };
    }
}
