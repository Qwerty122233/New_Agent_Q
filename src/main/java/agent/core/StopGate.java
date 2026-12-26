package agent.core;

import java.util.Optional;

// 收尾守门员接口（对应 wudao ADR 0007：正确性逻辑放在 loop 里，不放在 fail-open 的 hook 里）。
// 当模型准备给出最终答案（没有 toolCalls）时，AgentLoop 会调用它：
//   - 返回 Optional.empty()     → 放行，正常结束并返回 COMPLETED
//   - 返回 Optional.of(reason)  → 拦截，注入 [system note] 让模型继续完成（有最大次数上限）
@FunctionalInterface
public interface StopGate {
    Optional<String> check();
}
