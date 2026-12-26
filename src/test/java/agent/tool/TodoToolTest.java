package agent.tool;

import agent.core.AgentLoop;
import agent.core.LoopEvent;
import agent.core.Message;
import agent.core.Terminal;
import agent.core.ToolCall;
import agent.model.ScriptedModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TodoToolTest {

    @Test
    void stopGateBlocksWhileTodoIncompleteAndAllowsWhenCompleted() throws Exception {
        TodoTool todo = new TodoTool();
        String addPending = "{\"items\":[{\"id\":\"1\",\"content\":\"write tests\",\"status\":\"pending\"}]}";
        String markDone = "{\"items\":[{\"id\":\"1\",\"content\":\"write tests\",\"status\":\"completed\"}]}";

        ScriptedModel model = new ScriptedModel(List.of(
                new Message.Assistant("", List.of(new ToolCall("c1", "todo_write", addPending))),
                new Message.Assistant("trying to stop early", List.of()),
                new Message.Assistant("", List.of(new ToolCall("c2", "todo_write", markDone))),
                new Message.Assistant("all done", List.of())
        ));
        AgentLoop loop = new AgentLoop(model, "sys", List.of(todo), 10);
        loop.setStopGate(todo.stopGate());
        List<LoopEvent> events = new ArrayList<>();

        Terminal terminal = loop.run("build feature", events::add);

        assertEquals(Terminal.Reason.COMPLETED, terminal.reason());
        assertEquals("all done", terminal.finalMessage().content());
        long gateCount = events.stream().filter(LoopEvent.GateInjected.class::isInstance).count();
        assertEquals(1, gateCount);
    }

    @Test
    void stopGateCapsInsistsSoLoopCannotRunForever() throws Exception {
        TodoTool todo = new TodoTool();
        todo.execute("{\"items\":[{\"id\":\"1\",\"content\":\"never done\",\"status\":\"in_progress\"}]}");

        Message.Assistant earlyStop = new Message.Assistant("stopping anyway", List.of());
        // 1 次正常尝试 + 最多 2 次拦截重试 = 3 次模型调用
        ScriptedModel model = new ScriptedModel(List.of(earlyStop, earlyStop, earlyStop));
        AgentLoop loop = new AgentLoop(model, "sys", List.of(todo), 10);
        loop.setStopGate(todo.stopGate());
        List<LoopEvent> events = new ArrayList<>();

        Terminal terminal = loop.run("go", events::add);

        assertEquals(Terminal.Reason.COMPLETED, terminal.reason());
        assertEquals(3, model.calls());
        long gateCount = events.stream().filter(LoopEvent.GateInjected.class::isInstance).count();
        assertEquals(2, gateCount);
        assertTrue(events.stream().anyMatch(LoopEvent.GateInjected.class::isInstance));
    }
}
