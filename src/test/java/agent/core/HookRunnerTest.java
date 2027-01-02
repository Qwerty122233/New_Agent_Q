package agent.core;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HookRunnerTest {

    @Test
    void runsOnlyMatchingHooksInOrder() {
        List<String> executed = new ArrayList<>();
        HookRunner runner = new HookRunner(List.of(
                new HookRunner.Hook("before-1", HookRunner.Event.BEFORE_TOOL, ctx -> executed.add("b1:" + ctx.toolName())),
                new HookRunner.Hook("after-1", HookRunner.Event.AFTER_TOOL, ctx -> executed.add("a1:" + ctx.toolName())),
                new HookRunner.Hook("before-2", HookRunner.Event.BEFORE_TOOL, ctx -> executed.add("b2:" + ctx.detail()))
        ), msg -> {});

        runner.fire(HookRunner.Event.BEFORE_TOOL, new HookRunner.Context("read_file", "{}"));

        assertEquals(List.of("b1:read_file", "b2:{}"), executed);
    }

    @Test
    void exceptionInOneHookDoesNotStopFollowingHooks() {
        List<String> executed = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        HookRunner runner = new HookRunner(List.of(
                new HookRunner.Hook("boom", HookRunner.Event.BEFORE_TOOL, ctx -> {
                    throw new RuntimeException("webhook down");
                }),
                new HookRunner.Hook("ok", HookRunner.Event.BEFORE_TOOL, ctx -> executed.add("ran"))
        ), warnings::add);

        runner.fire(HookRunner.Event.BEFORE_TOOL, new HookRunner.Context("shell", "{}"));

        assertEquals(List.of("ran"), executed);
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("boom"));
        assertTrue(warnings.get(0).contains("webhook down"));
    }

    @Test
    void slowHookTimesOutWithoutBlockingFollowingHooks() {
        List<String> executed = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        HookRunner runner = new HookRunner(List.of(
                new HookRunner.Hook("slow", HookRunner.Event.SESSION_END, Duration.ofMillis(80), ctx -> {
                    Thread.sleep(2000);
                    executed.add("should-not-finish");
                }),
                new HookRunner.Hook("after-slow", HookRunner.Event.SESSION_END, ctx -> executed.add("continued"))
        ), warnings::add);

        runner.fire(HookRunner.Event.SESSION_END, HookRunner.Context.ofSessionEnd("exit"));

        assertEquals(List.of("continued"), executed);
        assertFalse(warnings.isEmpty());
        assertTrue(warnings.get(0).contains("timed out"));
    }

    @Test
    void adaptsLoopEventsToBeforeAndAfterToolHooks() {
        List<String> events = new ArrayList<>();
        HookRunner runner = new HookRunner(List.of(
                new HookRunner.Hook("b", HookRunner.Event.BEFORE_TOOL, ctx -> events.add("before:" + ctx.toolName())),
                new HookRunner.Hook("a", HookRunner.Event.AFTER_TOOL, ctx -> events.add("after:" + ctx.toolName() + "=" + ctx.detail()))
        ), msg -> {});

        var consumer = runner.asEventConsumer();
        ToolCall call = new ToolCall("c1", "read_file", "{}");
        consumer.accept(new LoopEvent.ToolCallStarted(1, call));
        consumer.accept(new LoopEvent.TextDelta(1, "ignored"));
        consumer.accept(new LoopEvent.ToolCallFinished(1, call, new Message.ToolResult("c1", "ok", false)));

        assertEquals(List.of("before:read_file", "after:c1=ok"), events);
    }
}
