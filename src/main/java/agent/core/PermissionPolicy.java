package agent.core;

import agent.tool.Tool;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

// 纯函数权限规则引擎（零 IO、不读键盘、100% 可单测）。
// 优先级从高到低：deny → ask → allow → mode 默认行为（fail-closed）。
public final class PermissionPolicy {

    // 参数级规则（参考 wudao permission-rules.ts）。
    // toolName 为 "*" 表示对所有工具生效；pattern 匹配 call.arguments()。
    public record ArgRule(String toolName, Pattern pattern, String reason) {
        public boolean matches(ToolCall call) {
            if (call == null || pattern == null) {
                return false;
            }
            boolean toolMatched = "*".equals(toolName) || toolName.equals(call.name());
            if (!toolMatched) {
                return false;
            }
            String args = call.arguments() == null ? "" : call.arguments();
            return pattern.matcher(args).find();
        }
    }

    private final PermissionMode mode;
    private final Set<String> denyTools;
    private final Set<String> askTools;
    private final Set<String> allowTools;
    private final List<ArgRule> denyRules;
    private final List<ArgRule> askRules;

    // 兼容旧 4 参构造：不传参数级规则
    public PermissionPolicy(PermissionMode mode,
                            Set<String> denyTools,
                            Set<String> askTools,
                            Set<String> allowTools) {
        this(mode, denyTools, askTools, allowTools, List.of(), List.of());
    }

    public PermissionPolicy(PermissionMode mode,
                            Set<String> denyTools,
                            Set<String> askTools,
                            Set<String> allowTools,
                            List<ArgRule> denyRules,
                            List<ArgRule> askRules) {
        this.mode = mode == null ? PermissionMode.DEFAULT : mode;
        this.denyTools = denyTools == null ? Set.of() : Set.copyOf(denyTools);
        this.askTools = askTools == null ? Set.of() : Set.copyOf(askTools);
        this.allowTools = allowTools == null ? Set.of() : Set.copyOf(allowTools);
        this.denyRules = denyRules == null ? List.of() : List.copyOf(denyRules);
        this.askRules = askRules == null ? List.of() : List.copyOf(askRules);
    }

    // 内置高危命令规则：即使在 AUTO 模式下也直接拒绝，不执行。
    public static List<ArgRule> defaultDenyRules() {
        return List.of(
                new ArgRule("shell",
                        Pattern.compile("(?i)\\brm\\s+-rf\\b"),
                        "dangerous command: rm -rf"),
                new ArgRule("shell",
                        Pattern.compile("(?i)\\bgit\\s+push\\b.*(--force|-f\\b)"),
                        "dangerous command: force push"),
                new ArgRule("shell",
                        Pattern.compile("(?i)\\bdel\\s+/[sqf]"),
                        "dangerous command: recursive/force delete"),
                new ArgRule("shell",
                        Pattern.compile("(?i)\\bformat\\s+[a-z]:"),
                        "dangerous command: disk format")
        );
    }

    // 内置敏感凭据路径规则：即使在 AUTO 模式下也必须由用户亲自确认（防止密钥外泄）。
    //防止读取.env文件或者.pem文件
    public static List<ArgRule> defaultAskRules() {
        return List.of(
                new ArgRule("*",
                        Pattern.compile("(?i)(^|[\\\\/\"'\\s])\\.env(\\.[a-z0-9_-]+)?($|[\\\\/\"'\\s])"),
                        "credential file: .env"),
                new ArgRule("*",
                        Pattern.compile("(?i)(id_rsa|id_ed25519|\\.pem\\b)"),
                        "credential material")
        );
    }

    public PermissionDecision decide(Tool tool, ToolCall call) {
        String name = call.name();
        if (denyTools.contains(name)) {
            return new PermissionDecision.Deny("denied by policy: " + name);
        }
        for (ArgRule rule : denyRules) {
            if (rule.matches(call)) {
                return new PermissionDecision.Deny(rule.reason());
            }
        }
        if (askTools.contains(name)) {
            return new PermissionDecision.Ask("ask rule: " + name);
        }
        for (ArgRule rule : askRules) {
            if (rule.matches(call)) {
                return new PermissionDecision.Ask(rule.reason());
            }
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
