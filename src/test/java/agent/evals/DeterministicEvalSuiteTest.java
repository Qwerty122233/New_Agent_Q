package agent.evals;

import agent.core.AgentLoop;
import agent.core.LoopEvent;
import agent.core.Message;
import agent.core.ProjectContext;
import agent.core.SkillLoader;
import agent.core.Terminal;
import agent.core.ToolCall;
import agent.model.ScriptedModel;
import agent.store.SessionRepair;
import agent.store.SessionStore;
import agent.tool.ReadFileTool;
import agent.tool.TodoTool;
import agent.tool.WriteFileTool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 确定性评测套件（对应 wudao ADR 0008）：
// ScriptedModel + 真实工具 + @TempDir，零网络、零成本，从端到端验证对外行为契约。
class DeterministicEvalSuiteTest {

    @Test
    void det01_readsRealFileAndAnswers(@TempDir Path workspace) throws Exception {
        Files.writeString(workspace.resolve("hello.txt"), "secret-value-42");
        ScriptedModel model = new ScriptedModel(List.of(
                new Message.Assistant("", List.of(new ToolCall("c1", "read_file", "{\"path\":\"hello.txt\"}"))),
                new Message.Assistant("Found secret-value-42", List.of())
        ));
        AgentLoop loop = new AgentLoop(model, "sys", List.of(new ReadFileTool(workspace)), 5);

        Terminal terminal = loop.run("read hello.txt", e -> {
        });

        assertEquals(Terminal.Reason.COMPLETED, terminal.reason());
        Message.ToolResult toolResult = (Message.ToolResult) loop.messages().get(2);
        assertEquals("secret-value-42", toolResult.content());
        assertEquals("Found secret-value-42", terminal.finalMessage().content());
    }

    @Test
    void det02_writeThenReadRoundTrip(@TempDir Path workspace) throws Exception {
        ScriptedModel model = new ScriptedModel(List.of(
                new Message.Assistant("", List.of(new ToolCall("c1", "write_file", "{\"path\":\"out.txt\",\"content\":\"hi evals\"}"))),
                new Message.Assistant("", List.of(new ToolCall("c2", "read_file", "{\"path\":\"out.txt\"}"))),
                new Message.Assistant("verified", List.of())
        ));
        AgentLoop loop = new AgentLoop(model, "sys",
                List.of(new WriteFileTool(workspace), new ReadFileTool(workspace)), 6);

        Terminal terminal = loop.run("write and verify", e -> {
        });

        assertEquals(Terminal.Reason.COMPLETED, terminal.reason());
        assertEquals("hi evals", Files.readString(workspace.resolve("out.txt")));
        Message.ToolResult readBack = (Message.ToolResult) loop.messages().get(4);
        assertEquals("hi evals", readBack.content());
    }

    @Test
    void det03_stopGateEnforcesTodoCompletion(@TempDir Path workspace) throws Exception {
        TodoTool todo = new TodoTool();
        ScriptedModel model = new ScriptedModel(List.of(
                new Message.Assistant("", List.of(new ToolCall("c1", "todo_write",
                        "{\"items\":[{\"id\":\"1\",\"content\":\"check\",\"status\":\"pending\"}]}"))),
                new Message.Assistant("premature", List.of()),
                new Message.Assistant("", List.of(new ToolCall("c2", "todo_write",
                        "{\"items\":[{\"id\":\"1\",\"content\":\"check\",\"status\":\"completed\"}]}"))),
                new Message.Assistant("done", List.of())
        ));
        AgentLoop loop = new AgentLoop(model, "sys", List.of(todo), 8);
        loop.setStopGate(todo.stopGate());
        List<LoopEvent> events = new ArrayList<>();

        Terminal terminal = loop.run("task", events::add);

        assertEquals(Terminal.Reason.COMPLETED, terminal.reason());
        assertTrue(events.stream().anyMatch(LoopEvent.GateInjected.class::isInstance));
    }

    @Test
    void det04_sessionCrashRepairOnLoad(@TempDir Path workspace) throws Exception {
        SessionStore store = new SessionStore(workspace.resolve("session.jsonl"));
        store.append(new Message.User("read"));
        store.append(new Message.Assistant("", List.of(new ToolCall("c1", "read_file", "{\"path\":\"a.txt\"}"))));
        // 模拟崩在工具执行前：没有写 ToolResult(c1)

        List<Message> repaired = SessionRepair.repairOrphanedToolCalls(store.load());

        assertEquals(3, repaired.size());
        Message.ToolResult synthetic = (Message.ToolResult) repaired.get(2);
        assertEquals("c1", synthetic.toolCallId());
        assertTrue(synthetic.isError());
    }

    @Test
    void det05_projectContextAndSkillsAreDeterministic(@TempDir Path workspace) throws Exception {
        Files.writeString(workspace.resolve("AGENTS.md"), "Always run m.cmd test.");
        Path b = workspace.resolve("skills/b");
        Path a = workspace.resolve("skills/a");
        Files.createDirectories(b);
        Files.createDirectories(a);
        Files.writeString(b.resolve("SKILL.md"), "---\nname: b\ndescription: skill B\n---\nbody");
        Files.writeString(a.resolve("SKILL.md"), "---\nname: a\ndescription: skill A\n---\nbody");

        String p1 = ProjectContext.load(workspace) + SkillLoader.formatCatalog(SkillLoader.discover(workspace));
        String p2 = ProjectContext.load(workspace) + SkillLoader.formatCatalog(SkillLoader.discover(workspace));

        assertEquals(p1, p2);
        assertTrue(p1.contains("Always run m.cmd test."));
        assertTrue(p1.indexOf("- a:") < p1.indexOf("- b:"));
    }
}
