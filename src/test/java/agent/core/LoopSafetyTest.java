package agent.core;

import agent.model.ScriptedModel;
import agent.tool.Tool;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LoopSafetyTest {

    //连续三次同工具+同参数  会报错
    @Test
    void detectsIdenticalCallsStreak() {
        LoopSafety safety = new LoopSafety();
        ToolCall same = new ToolCall("c1", "read_file", "{\"path\":\"a.java\"}");
        safety.record(same, false);
        safety.record(same, false);
        assertTrue(safety.detect().isEmpty());

        safety.record(same, false);
        var verdict = safety.detect();
        assertTrue(verdict.isPresent());
        assertEquals("identical_calls", verdict.get().kind());
    }

    @Test
    void detectsFailureStreakWithDifferentArgs() {
        LoopSafety safety = new LoopSafety();
        safety.record(new ToolCall("c1", "shell", "{\"command\":\"a\"}"), true);
        safety.record(new ToolCall("c2", "shell", "{\"command\":\"b\"}"), true);
        safety.record(new ToolCall("c3", "shell", "{\"command\":\"c\"}"), true);

        var verdict = safety.detect();
        assertTrue(verdict.isPresent());
        assertEquals("failure_streak", verdict.get().kind());
    }

    @Test
    void doesNotTriggerOnNormalVariedCalls() {
        LoopSafety safety = new LoopSafety();
        safety.record(new ToolCall("c1", "read_file", "{\"path\":\"a.java\"}"), false);
        safety.record(new ToolCall("c2", "read_file", "{\"path\":\"b.java\"}"), false);
        safety.record(new ToolCall("c3", "read_file", "{\"path\":\"c.java\"}"), false);
        assertTrue(safety.detect().isEmpty());
    }

    @Test
    void agentLoopWarnsThenAbortsOnRepeatedLoop() throws Exception {
        Tool echo = new Tool() {
            public ToolSpec spec() {
                return new ToolSpec("echo", "echo", "{}");
            }

            public String execute(String argumentsJson) {
                return "ok";
            }
        };
        Message.Assistant repeat = new Message.Assistant("", List.of(new ToolCall("c", "echo", "{}")));
        ScriptedModel model = new ScriptedModel(List.of(repeat, repeat, repeat, repeat, repeat, repeat));
        AgentLoop loop = new AgentLoop(model, "sys", List.of(echo), 10);
        List<LoopEvent> events = new ArrayList<>();

        Terminal terminal = loop.run("hi", events::add);

        assertEquals(Terminal.Reason.ABORTED, terminal.reason());
        List<LoopEvent.LoopDetected> alerts = events.stream()
                .filter(LoopEvent.LoopDetected.class::isInstance)
                .map(LoopEvent.LoopDetected.class::cast)
                .toList();
        assertEquals(2, alerts.size());
        assertEquals(1, alerts.get(0).attempt());
        assertEquals(2, alerts.get(1).attempt());
    }
}
