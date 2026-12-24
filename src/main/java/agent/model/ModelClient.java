package agent.model;

import agent.core.Message;
import agent.core.ModelUsage;
import agent.core.ToolSpec;

import java.util.List;
import java.util.function.Consumer;

public interface ModelClient {

    Message.Assistant complete(String systemPrompt, List<Message> messages, List<ToolSpec> tools) throws Exception;

    // 流式版：支持边生成边通知的实现（如 DeepSeekClient）会覆盖它。
    // 默认退回非流式：拿到完整回复后一次性喂给 onText，对假模型和老测试透明。
    default Message.Assistant complete(String systemPrompt, List<Message> messages, List<ToolSpec> tools,
                                       Consumer<String> onText) throws Exception {
        Message.Assistant assistant = complete(systemPrompt, messages, tools);
        onText.accept(assistant.content());
        return assistant;
    }

    // 流式 + 用量回调版：支持返回真实 usage 的实现（如 DeepSeekClient）会覆盖它。
    // 默认直接委托给 4 参版本，对假模型和老测试完全透明。
    default Message.Assistant complete(String systemPrompt, List<Message> messages, List<ToolSpec> tools,
                                       Consumer<String> onText, Consumer<ModelUsage> onUsage) throws Exception {
        return complete(systemPrompt, messages, tools, onText);
    }

    // 流式 + 用量 + 思考链（reasoning_content）回调版。
    // 默认委托给 5 参版本，对非推理模型和老测试完全透明。
    default Message.Assistant complete(String systemPrompt, List<Message> messages, List<ToolSpec> tools,
                                       Consumer<String> onText, Consumer<ModelUsage> onUsage,
                                       Consumer<String> onReasoning) throws Exception {
        return complete(systemPrompt, messages, tools, onText, onUsage);
    }
}
/** 模型端口
模型端口  输入系统提示词、消息列表和可用工具  返回一条Assistant回复
 内核只认识这个接口  不知道背后是哪家模型
 */