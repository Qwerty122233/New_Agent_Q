package agent;

import java.util.List;

public interface ModelClient {

    Message.Assistant complete(String systemPrompt, List<Message> messages, List<ToolSpec> tools) throws Exception;
}
/** 模型端口
模型端口  输入系统提示词、消息列表和可用工具  返回一条Assistant回复
 内核只认识这个接口  不知道背后是哪家模型
 */