package agent.store;

import agent.core.Message;
import agent.core.ToolCall;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

// 会话修复：处理崩溃或撕裂写入留下的"悬空 tool_call"（对应 wudao core/src/session/validate.ts）。
// 纯函数、不改磁盘、幂等（对修过的结果再修一次，内容完全不变）。
public final class SessionRepair {

    static final String UNAVAILABLE = "[session resumed: previous tool result unavailable]";

    private SessionRepair() {
    }

    // 扫描消息列表：每个带 toolCalls 的 Assistant 后面，如果缺少对应的 ToolResult，
    // 就在紧跟的连续 ToolResult 之后补一条合成结果，保证发给模型的消息序列合法（不触发 400）。
    public static List<Message> repairOrphanedToolCalls(List<Message> messages) {
        List<Message> out = new ArrayList<>(messages.size());
        int i = 0;
        while (i < messages.size()) {
            Message m = messages.get(i++);
            out.add(m);
            if (!(m instanceof Message.Assistant a) || a.toolCalls().isEmpty()) {
                continue;
            }
            // 先消费紧跟在 Assistant 后面的所有连续 ToolResult，记下已回答的 toolCallId
            Set<String> answered = new HashSet<>();
            while (i < messages.size() && messages.get(i) instanceof Message.ToolResult r) {
                answered.add(r.toolCallId());
                out.add(r);
                i++;
            }
            // 没被回答的 toolCall 就是孤儿，按原顺序补上合成结果
            for (ToolCall call : a.toolCalls()) {
                if (!answered.contains(call.id())) {
                    out.add(new Message.ToolResult(call.id(), UNAVAILABLE, true));
                }
            }
        }
        return out;
    }
}
