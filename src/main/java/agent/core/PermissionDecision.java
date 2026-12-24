package agent.core;

// 权限策略的"三态判决"结果（参考 wudao core 的 PermissionDecision）。
// 用 sealed interface + record，调用方可以用 switch 穷尽匹配，不会漏掉某种判决。
public sealed interface PermissionDecision {

    // 直接放行，不问用户
    record Allow() implements PermissionDecision {
    }

    // 直接拒绝，不问用户，把 reason 反馈给模型
    record Deny(String reason) implements PermissionDecision {
    }

    // 需要主线程串行弹窗问用户 [y/n]，reason 用来告诉用户为什么要问
    record Ask(String reason) implements PermissionDecision {
    }
}
