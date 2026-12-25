package agent.tool;

import agent.core.AgentLoop;
import agent.core.Terminal;
import agent.core.ToolSpec;
import agent.model.ModelClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;

// TODO(S8-C): 子代理工具 task（参考 wudao core/src/agents/subagent.ts）。
// 本质：把一个全新的、隔离上下文的 AgentLoop 包装成一个普通 Tool。
// 父 Agent 调 task 时，子代理自己跑多轮排查，最后只把简洁的总结返回给父 Agent。
public final class TaskTool implements Tool {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String CHILD_SYSTEM_PROMPT =
            "You are a focused read-only sub-agent. Investigate the subtask using your available read-only tools "
                    + "and return a concise, factual summary for the parent agent.";//写给子智能体（sub-agent）的系统提示词（System Prompt

    private final ModelClient model;
    private final List<Tool> childTools;
    private final int maxTurns;

    public TaskTool(ModelClient model, List<Tool> childTools, int maxTurns) {
        if (maxTurns <= 0) {
            throw new IllegalArgumentException("maxTurns must be > 0");
        }
        this.model = model;
        // 安全过滤：禁止套娃（过滤掉 TaskTool 自己）且默认只给只读工具
        this.childTools = childTools == null ? List.of() : childTools.stream()
                .filter(t -> !(t instanceof TaskTool) && t.readOnly())
                .toList();
        this.maxTurns = maxTurns;
    }

    @Override
    public ToolSpec spec() {
        return new ToolSpec(
                "task",
                "Delegate a focused read-only investigation subtask to an isolated sub-agent and return its concise final summary.",
                """
                {"type":"object","properties":{"prompt":{"type":"string","description":"clear subtask instructions for the sub-agent"}},"required":["prompt"]}
                """
        );
    }

    @Override
    public String execute(String argumentsJson) throws Exception {
        JsonNode args = JSON.readTree(argumentsJson);
        String prompt = args.path("prompt").asText("");
        if (prompt.isBlank()) {
            throw new IllegalArgumentException("prompt is required");
        }
        // 全新 AgentLoop：独立空账本、独立 maxTurns、受限只读工具集
        AgentLoop child = new AgentLoop(model, CHILD_SYSTEM_PROMPT, childTools, maxTurns);
        Terminal terminal = child.run(prompt, e -> {
        });
        String content = terminal.finalMessage() == null ? "" : terminal.finalMessage().content();
        return switch (terminal.reason()) {
            case COMPLETED -> content;
            case MAX_TURNS -> "[sub-agent reached max turns] " + content;
            case ABORTED -> "[sub-agent aborted: loop detected] " + content;
        };
    }

    @Override
    public boolean readOnly() {
        // 子代理只持有只读工具，本身不修改工作区文件
        return true;
    }
}
