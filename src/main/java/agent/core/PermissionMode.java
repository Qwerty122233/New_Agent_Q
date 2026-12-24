package agent.core;

// 权限模式（对齐 wudao engine/src/services/permission-modes.ts）。
// 决定"当没有命中任何显式 deny / ask / allow 规则时，默认怎么办"。
public enum PermissionMode {
    // 默认模式：只读工具直接 ALLOW，其余一律 ASK（fail-closed）
    DEFAULT,
    // 规划模式：只读工具直接 ALLOW，其余一律 DENY（不问人、不打断）
    PLAN,
    // 严格模式：除了显式 allow 之外，全部 ASK（连 read_file 也问）
    ASK,
    // 全自动模式：除了显式 deny / ask 之外，全部 ALLOW
    AUTO
}
