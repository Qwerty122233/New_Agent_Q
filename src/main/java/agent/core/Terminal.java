package agent.core;

// 循环是怎么结束的。正常终止用返回值表达，不靠抛异常（参考 wudao core/src/types.ts 的 Terminal）。
//
// finalMessage：本次 run 里模型的最后一条 Assistant 回复。
//   COMPLETED 时是最终答案；MAX_TURNS 时是轮数用完前的最后一条（可能带着还没执行的 toolCalls）。
//   两种情况下都不为 null，调用方不用判空。
public record Terminal(Reason reason, Message.Assistant finalMessage) {

    public enum Reason {
        COMPLETED,   // 模型给出了不带工具调用的回复
        MAX_TURNS,   // 轮数用完，任务还没做完
        ABORTED      // 被循环安全检测（LoopSafety）强制中止
    }
}
