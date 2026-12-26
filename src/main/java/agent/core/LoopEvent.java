package agent.core;

// 循环里每发生一件事，就发一个类型化事件（参考 wudao core/src/loop/loop.ts 的 LoopEvent）。
// 风格和 Message.java 一致：sealed interface + record，消费端可以用 switch 穷尽匹配。
//
// 为什么每个事件都带 turn：
//   事件是一条流，消费者（日志、UI、落盘）经常需要知道"这件事属于第几轮"，
//   用它可以分组展示、对齐日志、排查"第几轮出的问题"，以后做并发或子代理时也靠它区分来源。
public sealed interface LoopEvent {

    // 一轮开始（准备调模型之前）
    record TurnStarted(int turn) implements LoopEvent {
    }

    // 模型流式吐出的一段思考过程（推理模型的 reasoning_content）
    record ReasoningDelta(int turn, String text) implements LoopEvent {
    }

    // 模型流式吐出的一段文本
    record TextDelta(int turn, String text) implements LoopEvent {
    }

    // 模型这次调用结束，带完整消息（S3 实时落盘直接用它）
    record ModelCallFinished(int turn, Message.Assistant message) implements LoopEvent {
    }

    // 某个工具调用开始执行
    record ToolCallStarted(int turn, ToolCall call) implements LoopEvent {
    }

    // 某个工具调用结束；带 call 是为了和 Started 配对、方便打印
    record ToolCallFinished(int turn, ToolCall call, Message.ToolResult result) implements LoopEvent {
    }

    // 发生了一次压缩，账本里追加了一条 Summary
    record Compacted(int turn, Message.Summary summary) implements LoopEvent {
    }

    // 某次模型调用结束时返回真实 token 用量（含 KV cache 命中数）
    record Usage(int turn, ModelUsage usage) implements LoopEvent {
    }

    // StopGate 拦截了过早结束，向账本注入了一条提醒（ADR 0007）
    record GateInjected(int turn, String note) implements LoopEvent {
    }

    // 检测到可能的工具死循环：attempt=1 为提醒自救，attempt=2 为强制中止
    record LoopDetected(int turn, String kind, String evidence, int attempt) implements LoopEvent {
    }

    // 一轮结束（工具都跑完，或者没有工具调用）
    record TurnFinished(int turn, int toolCallCount) implements LoopEvent {
    }

}
