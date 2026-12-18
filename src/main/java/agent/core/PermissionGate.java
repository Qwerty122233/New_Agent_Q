package agent.core;

import agent.tool.Tool;

// 每个工具调用执行前，循环都会问它一次：放不放行。
// 返回 true 执行，返回 false 变成 "error: permission denied" 的结果送回模型。
// 循环本身不知道谁来回答：可以是"全部允许"，可以是终端里问你 y/n，以后也可以是规则表。
public interface PermissionGate {
    boolean allow(Tool tool, ToolCall call);
}
