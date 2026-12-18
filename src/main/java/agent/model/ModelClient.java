package agent.model;

import agent.core.Message;
import agent.core.ToolSpec;

import java.util.List;

public interface ModelClient {

    Message.Assistant complete(String systemPrompt, List<Message> messages, List<ToolSpec> tools) throws Exception;

    // 流式版：支持边生成边通知的实现（如 DeepSeekClient）会覆盖它。
    // 默认退回非流式：拿到完整回复后一次性喂给 onText，对假模型和老测试透明。
    default Message.Assistant complete(String systemPrompt, List<Message> messages, List<ToolSpec> tools,
                                       java.util.function.Consumer<String> onText) throws Exception {
        Message.Assistant assistant = complete(systemPrompt, messages, tools);
        onText.accept(assistant.content());
        return assistant;
    }
}
/** 模型端口
模型端口  输入系统提示词、消息列表和可用工具  返回一条Assistant回复
 内核只认识这个接口  不知道背后是哪家模型
 */