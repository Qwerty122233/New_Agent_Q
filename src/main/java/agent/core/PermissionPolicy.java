package agent.core;

import agent.tool.Tool;

import java.util.Set;

// 纯函数权限规则引擎（零 IO、不读键盘、100% 可单测）。
// 优先级从高到低：deny → ask → allow → mode 默认行为（fail-closed）。
public final class PermissionPolicy {

    private final PermissionMode mode;
    private final Set<String> denyTools;
    private final Set<String> askTools;
    private final Set<String> allowTools;

    public PermissionPolicy(PermissionMode mode,
                            Set<String> denyTools,
                            Set<String> askTools,
                            Set<String> allowTools) {
        this.mode = mode == null ? PermissionMode.DEFAULT : mode;
        this.denyTools = denyTools == null ? Set.of() : Set.copyOf(denyTools);
        this.askTools = askTools == null ? Set.of() : Set.copyOf(askTools);
        this.allowTools = allowTools == null ? Set.of() : Set.copyOf(allowTools);
    }

    public PermissionDecision decide(Tool tool, ToolCall call) {
        String name = call.name();
        if (denyTools.contains(name)) {
            return new PermissionDecision.Deny("denied by policy: " + name);
        }
        if (askTools.contains(name)) {
            return new PermissionDecision.Ask("ask rule: " + name);
        }
        if (allowTools.contains(name)) {
            return new PermissionDecision.Allow();
        }
        // 都没命中规则时，按 mode 决定；只信任显式 readOnly() == true（fail-closed）
        return switch (mode) {
            case PLAN -> tool.readOnly()
                    ? new PermissionDecision.Allow()
                    : new PermissionDecision.Deny("plan mode is read-only");
            case DEFAULT -> tool.readOnly()
                    ? new PermissionDecision.Allow()
                    : new PermissionDecision.Ask("requires confirmation");
            case ASK -> new PermissionDecision.Ask("ask mode requires confirmation");
            case AUTO -> new PermissionDecision.Allow();
        };
    }
}
