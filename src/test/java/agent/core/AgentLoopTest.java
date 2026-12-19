package agent.core;

import agent.model.ScriptedModel;
import agent.tool.Tool;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AgentLoopTest {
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
    private static Tool boom() {
        return new Tool() {
            public ToolSpec spec() {
                return new ToolSpec("boom", "always fails", "{}");
            }

            public String execute(String argumentsJson) {
                throw new RuntimeException("kaboom");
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
    void toolRoundTrip() throws Exception {
        ScriptedModel model = new ScriptedModel(List.of(call("c1", "echo"), say("done")));
        AgentLoop loop = new AgentLoop(model, "sys", List.of(echo()), 5);
        assertEquals("done", loop.run("hi"));
        List<Message> messages = loop.messages();
        assertEquals(4, messages.size());
        assertInstanceOf(Message.User.class, messages.get(0));
        assertInstanceOf(Message.Assistant.class, messages.get(1));
        assertEquals(new Message.ToolResult("c1", "echo:{}"), messages.get(2));
        assertEquals(say("done"), messages.get(3));
    }

    @Test
    void finishesImmediatelyWithoutToolCalls() throws Exception {
        ScriptedModel model = new ScriptedModel(List.of(say("hello")));
        AgentLoop loop = new AgentLoop(model, "sys", List.of(echo()), 5);

        assertEquals("hello", loop.run("hi"));
        assertEquals(2, loop.messages().size());
    }

    @Test
    void unknownToolBecomesAnErrorResult() throws Exception {
        ScriptedModel model = new ScriptedModel(List.of(call("c1", "nope"), say("ok")));
        AgentLoop loop = new AgentLoop(model, "sys", List.of(echo()), 5);

        assertEquals("ok", loop.run("hi"));

        Message.ToolResult result = assertInstanceOf(Message.ToolResult.class, loop.messages().get(2));
        assertTrue(result.content().startsWith("error: unknown tool"));
    }

    @Test
    void toolExceptionBecomesAnErrorResult() throws Exception {
        ScriptedModel model = new ScriptedModel(List.of(call("c1", "boom"), say("ok")));
        AgentLoop loop = new AgentLoop(model, "sys", List.of(boom()), 5);

        assertEquals("ok", loop.run("hi"));

        Message.ToolResult result = assertInstanceOf(Message.ToolResult.class, loop.messages().get(2));
        assertTrue(result.content().contains("kaboom"));
    }

    @Test
    void everyToolCallGetsAResult() throws Exception {
        Message.Assistant two = new Message.Assistant("",
                List.of(new ToolCall("c1", "echo", "{}"), new ToolCall("c2", "echo", "{}")));
        ScriptedModel model = new ScriptedModel(List.of(two, say("ok")));
        AgentLoop loop = new AgentLoop(model, "sys", List.of(echo()), 5);

        loop.run("hi");

        List<Message> messages = loop.messages();
        assertEquals(5, messages.size());
        assertEquals(new Message.ToolResult("c1", "echo:{}"), messages.get(2));
        assertEquals(new Message.ToolResult("c2", "echo:{}"), messages.get(3));
    }

    @Test
    void stopsAfterMaxTurns() {
        ScriptedModel model = new ScriptedModel(List.of(
                call("c1", "echo"), call("c2", "echo"), call("c3", "echo"), call("c4", "echo")));
        AgentLoop loop = new AgentLoop(model, "sys", List.of(echo()), 3);

        assertThrows(IllegalStateException.class, () -> loop.run("hi"));
        assertEquals(3, model.calls());
    }

    @Test
    void secondModelCallSeesTheToolResult() throws Exception {
        ScriptedModel model = new ScriptedModel(List.of(call("c1", "echo"), say("done")));
        AgentLoop loop = new AgentLoop(model, "sys", List.of(echo()), 5);

        loop.run("hi");

        List<Message> second = model.received().get(1);
        assertInstanceOf(Message.ToolResult.class, second.get(second.size() - 1));
    }
    // 测什么：gate 拒绝时，工具不执行，结果变成 permission denied，循环照常继续
    @Test
    void deniedToolBecomesAnErrorResult() throws Exception {
        ScriptedModel model = new ScriptedModel(List.of(call("c1", "echo"), say("ok")));
        AgentLoop loop = new AgentLoop(model, "sys", List.of(echo()), 5, (tool, call) -> false);
        assertEquals("ok", loop.run("hi"));
        Message.ToolResult result = assertInstanceOf(Message.ToolResult.class, loop.messages().get(2));
        assertEquals("error: permission denied", result.content());
    }

    // 测什么：配了 Compactor 时，模型收到的是压缩后的投影，但账本里还是完整内容
    @Test
    void modelSeesCompactedProjectionButLedgerStaysIntact() throws Exception {
        ScriptedModel model = new ScriptedModel(List.of(say("ok")));
        AgentLoop loop = new AgentLoop(model, "sys", List.of(echo()), 5, (tool, call) -> true, chunk -> {
        }, new Compactor(100, 0));

        String longOutput = "x".repeat(500);
        loop.restore(List.of(
                new Message.User("earlier"),
                new Message.Assistant("", List.of(new ToolCall("c1", "echo", "{}"))),
                new Message.ToolResult("c1", longOutput),
                say("done earlier")));

        loop.run("hi");

        List<Message> received = model.received().get(0);
        Message.ToolResult projected = (Message.ToolResult) received.get(2);
        assertTrue(projected.content().contains("chars omitted"));

        Message.ToolResult ledger = (Message.ToolResult) loop.messages().get(2);
        assertEquals(500, ledger.content().length());
    }
}
