package agent.core;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

// fail-open Hooks 运行器骨架（对照 wudao ADR 0007）：
// 和 StopGate（主循环内，fail-closed）形成鲜明对比——
// Hooks 挂在 LoopEvent 旁路上，任何钩子抛异常或超时，只记警告、绝不中断主循环。
public final class HookRunner {

    public enum Event {
        BEFORE_TOOL,
        AFTER_TOOL,
        SESSION_END
    }

    public record Context(String toolName, String detail) {
        public static Context ofSessionEnd(String summary) {
            return new Context("", summary == null ? "" : summary);
        }
    }

    @FunctionalInterface
    public interface Handler {
        void run(Context ctx) throws Exception;
    }

    public record Hook(String name, Event event, Duration timeout, Handler handler) {
        public Hook(String name, Event event, Handler handler) {
            this(name, event, Duration.ofSeconds(2), handler);
        }
    }

    private final List<Hook> hooks;
    private final Consumer<String> warn;

    public HookRunner(List<Hook> hooks, Consumer<String> warn) {
        this.hooks = hooks == null ? List.of() : List.copyOf(hooks);
        this.warn = warn == null ? msg -> {
        } : warn;
    }

    //-------------TODO(HK-1)-------------
    // 执行指定事件下的所有钩子（核心铁律：fail-open）。
    // 任何一个钩子抛异常或超时，只调用 warn 记录警告，绝不中断主循环或影响后续钩子。
    public void fire(Event event, Context ctx) {
        if (event == null || hooks.isEmpty()) {
            return;
        }
        Context safeCtx = ctx == null ? new Context("", "") : ctx;
        for (Hook hook : hooks) {
            if (hook.event() != event) {
                continue;
            }
            long timeoutMs = hook.timeout() == null ? 2000L : Math.max(1L, hook.timeout().toMillis());
            CompletableFuture<Void> task = CompletableFuture.runAsync(() -> {
                try {
                    hook.handler().run(safeCtx);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            //这段代码就是 HookRunner 的 fail-open（失败不阻断）保护罩（HookRunner.java），保证任何一个钩子卡死或报错，都绝不会拖垮主对话循环
            //第一个get是等后台线程里的钩子跑完，最多等 timeoutMs 毫秒
            try {
                task.get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                task.cancel(true);
                warn.accept("[hook warning] " + hook.name() + " timed out after " + timeoutMs + "ms");
            } catch (Throwable t) {
                Throwable cause = t.getCause() != null ? t.getCause() : t;
                warn.accept("[hook warning] " + hook.name() + " failed: " + cause.getMessage());
            }
        }
    }
    //-------------TODO(HK-1)-------------

    //-------------TODO(HK-2)-------------
    // 把 LoopEvent 旁路适配成 HookRunner.fire(...)：AgentLoop 内核一行不用改。
    public Consumer<LoopEvent> asEventConsumer() {
        return event -> {
            if (event instanceof LoopEvent.ToolCallStarted e) {
                fire(Event.BEFORE_TOOL, new Context(e.call().name(), e.call().arguments()));
            } else if (event instanceof LoopEvent.ToolCallFinished e) {
                fire(Event.AFTER_TOOL, new Context(e.result().toolCallId(), e.result().content()));
            }
        };
    }
    //-------------TODO(HK-2)-------------
}
