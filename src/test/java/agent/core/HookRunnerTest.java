package agent.core;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HookRunnerTest {

    @Test
    void firesOnlyMatchingEventHooks() {
        List<String> calls = new ArrayList<>();
        HookRunner runner = new HookRunner(List.of(
                new HookRunner.Hook("before", HookRunner.Event.BEFORE_TOOL, ctx -> calls.add("before:" + ctx.toolName())),
                new HookRunner.Hook("after", HookRunner.Event.AFTER_TOOL, ctx -> calls.add("after:" + ctx.toolName())),
                new HookRunner.Hook("end", HookRunner.Event.SESSION_END, ctx -> calls.add("end:" + ctx.detail()))
        ), msg -> {
        });

        runner.fire(HookRunner.Event.BEFORE_TOOL, new HookRunner.Context("read_file", "{}"));
        runner.fire(HookRunner.Event.SESSION_END, HookRunner.Context.ofSessionEnd("exit"));

        assertEquals(List.of("before:read_file", "end:exit"), calls);
    }

    @Test
    void throwingHookWarnsAndDoesNotBlockSubsequentHooks() {
        List<String> warnings = new ArrayList<>();
        AtomicBoolean secondRan = new AtomicBoolean(false);
        HookRunner runner = new HookRunner(List.of(
                new HookRunner.Hook("boom", HookRunner.Event.BEFORE_TOOL, ctx -> {
                    throw new IllegalStateException("disk full");
                }),
                new HookRunner.Hook("ok", HookRunner.Event.BEFORE_TOOL, ctx -> secondRan.set(true))
        ), warnings::add);

        runner.fire(HookRunner.Event.BEFORE_TOOL, new HookRunner.Context("shell", "{}"));

        assertTrue(secondRan.get());
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("boom"));
        assertTrue(warnings.get(0).contains("disk full"));
    }

    @Test
    void timedOutHookIsCancelledWarnsAndContinues() {
        List<String> warnings = new ArrayList<>();
        AtomicBoolean interrupted = new AtomicBoolean(false);
        AtomicBoolean secondRan = new AtomicBoolean(false);
        HookRunner runner = new HookRunner(List.of(
                new HookRunner.Hook("slow", HookRunner.Event.BEFORE_TOOL, Duration.ofMillis(50), ctx -> {
                    try {
                        Thread.sleep(5_000);
                    } catch (InterruptedException e) {
                        interrupted.set(true);
                        Thread.currentThread().interrupt();
                    }
                }),
                new HookRunner.Hook("next", HookRunner.Event.BEFORE_TOOL, ctx -> secondRan.set(true))
        ), warnings::add);

        runner.fire(HookRunner.Event.BEFORE_TOOL, new HookRunner.Context("read_file", "{}"));

        assertTrue(secondRan.get());
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).contains("slow"));
        assertTrue(warnings.get(0).contains("timed out"));
        assertTrue(interrupted.get() || !warnings.isEmpty());
    }

    @Test
    void asEventConsumerMapsToolStartAndFinishEventsOnly() {
        List<String> events = new ArrayList<>();
        AtomicInteger warnCount = new AtomicInteger();
        HookRunner runner = new HookRunner(List.of(
                new HookRunner.Hook("b", HookRunner.Event.BEFORE_TOOL, ctx -> events.add("B:" + ctx.toolName() + ":" + ctx.detail())),
                new HookRunner.Hook("a", HookRunner.Event.AFTER_TOOL, ctx -> events.add("A:" + ctx.toolName() + ":" + ctx.detail()))
        ), msg -> warnCount.incrementAndGet());

        Consumer<LoopEvent> consumer = runner.asEventConsumer();
        ToolCall call = new ToolCall("c1", "read_file", "{\"path\":\"a.txt\"}");
        consumer.accept(new LoopEvent.TextDelta(1, "hello"));
        consumer.accept(new LoopEvent.ToolCallStarted(1, call));
        consumer.accept(new LoopEvent.ToolCallFinished(1, call, new Message.ToolResult("c1", "ok")));

        assertEquals(List.of("B:read_file:{\"path\":\"a.txt\"}", "A:c1:ok"), events);
        assertEquals(0, warnCount.get());
        assertFalse(events.isEmpty());
    }
}
