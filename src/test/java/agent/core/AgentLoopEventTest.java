package agent.core;

import agent.model.ScriptedModel;
import agent.tool.Tool;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

// 事件化循环的测试。不联网、不要 API key，用 ScriptedModel + 假工具。
class AgentLoopEventTest {

    private static Tool echo() {
        return new Tool() {
            public ToolSpec spec() {
                return new ToolSpec("echo", "echoes input", "{}");
            }

            public String execute(String argumentsJson) {
                return "echo:" + argumentsJson;
            }
        };
    }

    private static Message.Assistant call(String id, String tool) {
        return new Message.Assistant("", List.of(new ToolCall(id, tool, "{}")));
    }

    private static Message.Assistant say(String text) {
        return new Message.Assistant(text, null);
    }

    @Test
    void plainAnswerEmitsEventsAndCompletes() throws Exception {
        Message.Assistant reply = say("hello");
        ScriptedModel model = new ScriptedModel(List.of(reply));
        AgentLoop loop = new AgentLoop(model, "sys", List.of(), 5);
        List<LoopEvent> events = new ArrayList<>();

        Terminal terminal = loop.run("hi", events::add);

        assertEquals(Terminal.Reason.COMPLETED, terminal.reason());
        assertEquals(reply, terminal.finalMessage());
        assertEquals(List.of(
                new LoopEvent.TurnStarted(1),
                new LoopEvent.TextDelta(1, "hello"),
                new LoopEvent.ModelCallFinished(1, reply),
                new LoopEvent.TurnFinished(1, 0)
        ), events);
    }

    @Test
    void toolCallEmitsPairedStartAndFinish() throws Exception {
        ToolCall c1 = new ToolCall("c1", "echo", "{}");
        Message.Assistant first = new Message.Assistant("", List.of(c1));
        Message.Assistant second = say("done");
        ScriptedModel model = new ScriptedModel(List.of(first, second));
        AgentLoop loop = new AgentLoop(model, "sys", List.of(echo()), 5);
        List<LoopEvent> events = new ArrayList<>();

        Terminal terminal = loop.run("hi", events::add);

        assertEquals(Terminal.Reason.COMPLETED, terminal.reason());
        assertEquals(second, terminal.finalMessage());
        assertEquals(List.of(
                new LoopEvent.TurnStarted(1),
                new LoopEvent.ModelCallFinished(1, first),
                new LoopEvent.ToolCallStarted(1, c1),
                new LoopEvent.ToolCallFinished(1, c1, new Message.ToolResult("c1", "echo:{}")),
                new LoopEvent.TurnFinished(1, 1),
                new LoopEvent.TurnStarted(2),
                new LoopEvent.TextDelta(2, "done"),
                new LoopEvent.ModelCallFinished(2, second),
                new LoopEvent.TurnFinished(2, 0)
        ), events);
    }

    @Test
    void maxTurnsReturnsTerminalInsteadOfThrowing() throws Exception {
        Message.Assistant c1 = call("c1", "echo");
        Message.Assistant c2 = call("c2", "echo");
        ScriptedModel model = new ScriptedModel(List.of(c1, c2));
        AgentLoop loop = new AgentLoop(model, "sys", List.of(echo()), 2);
        List<LoopEvent> events = new ArrayList<>();

        Terminal terminal = loop.run("hi", events::add);

        assertEquals(Terminal.Reason.MAX_TURNS, terminal.reason());
        assertEquals(c2, terminal.finalMessage());
        assertEquals(List.of(
                new LoopEvent.TurnStarted(1),
                new LoopEvent.ModelCallFinished(1, c1),
                new LoopEvent.ToolCallStarted(1, c1.toolCalls().get(0)),
                new LoopEvent.ToolCallFinished(1, c1.toolCalls().get(0), new Message.ToolResult("c1", "echo:{}")),
                new LoopEvent.TurnFinished(1, 1),
                new LoopEvent.TurnStarted(2),
                new LoopEvent.ModelCallFinished(2, c2),
                new LoopEvent.ToolCallStarted(2, c2.toolCalls().get(0)),
                new LoopEvent.ToolCallFinished(2, c2.toolCalls().get(0), new Message.ToolResult("c2", "echo:{}")),
                new LoopEvent.TurnFinished(2, 1)
        ), events);

        // 老接口仍然抛 IllegalStateException
        ScriptedModel model2 = new ScriptedModel(List.of(c1, c2));
        AgentLoop loop2 = new AgentLoop(model2, "sys", List.of(echo()), 2);
        assertThrows(IllegalStateException.class, () -> loop2.run("hi"));
    }
}
