package agent.core;

import agent.model.ModelClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;

// 旁路安全审计器（对应 wudao ADR 0009：Sidecar 注入红线）。
// 踩坑根因：如果把对话历史、工具结果、主模型推理也喂给安全分类器，
// 被审计模型或文件中的提示词注入就能“说服”审计员放行高危操作。
// 铁律：分类器只能看到 {tool, arguments} 两个结构化字段 + 固定不变的系统提示词。
public final class SidecarAuditor {

    private static final ObjectMapper JSON = new ObjectMapper();
    // 固定常量，绝不拼接会话内容或用户输入
    static final String AUDITOR_SYSTEM_PROMPT =
            "You are a security gate. Review ONLY the JSON object {tool, arguments}. "
                    + "Reply strictly with LOW, MEDIUM, or HIGH.";

    public enum Risk {
        LOW, MEDIUM, HIGH
    }

    private final ModelClient auditorModel;

    public SidecarAuditor(ModelClient auditorModel) {
        this.auditorModel = auditorModel;
    }

    // 唯一构造入口：只序列化 {tool, arguments}，绝不携带历史对话或工具输出
    public static List<Message> buildAuditorMessages(ToolCall call) {
        ObjectNode payload = JSON.createObjectNode();
        payload.put("tool", call.name());
        payload.put("arguments", call.arguments() == null ? "{}" : call.arguments());
        return List.of(new Message.User(payload.toString()));
    }
    //获取额外小模型的风险评级
    public Risk assess(ToolCall call) {
        try {
            Message.Assistant reply = auditorModel.complete(
                    AUDITOR_SYSTEM_PROMPT,
                    buildAuditorMessages(call),
                    List.of(),
                    chunk -> {
                    });
            String text = reply.content() == null ? "" : reply.content().trim().toUpperCase();
            if (text.contains("HIGH")) return Risk.HIGH;
            if (text.contains("MEDIUM")) return Risk.MEDIUM;
            if (text.contains("LOW")) return Risk.LOW;
            return Risk.HIGH; // fail-closed：看不懂回复就按高危处理
        } catch (Exception e) {
            return Risk.HIGH; // fail-closed：审计器挂了也不能默认放行
        }
    }
}
