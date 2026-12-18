package agent.core;
import  java.util.List;

public sealed interface Message {

    record User(String content) implements Message {
    }

    record Assistant(String content, List<ToolCall> toolCalls) implements Message {
        public  Assistant{
            content = content == null ? "" :content;
            toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        }

    }
    record ToolResult(String toolCallId, String content) implements Message {
    }
}
/***对话里面的一条记录的类型   只允许三种
 * 1.User 用户说的话
 * 2.Assistant 模型的回复，包括文本和零到多个工具调用
 * 3.ToolResult  我们程序执行完工具后的结果
 */