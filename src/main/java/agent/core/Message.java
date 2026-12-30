package agent.core;
import  java.util.List;

public sealed interface Message {

    record User(String content) implements Message {
    }

    record Assistant(String content, List<ToolCall> toolCalls, String reasoningContent) implements Message {
        public Assistant {
            content = content == null ? "" : content;
            toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
            reasoningContent = reasoningContent == null ? "" : reasoningContent;
        }

        // 兼容旧 2 参构造：不传思考链时默认空串
        public Assistant(String content, List<ToolCall> toolCalls) {
            this(content, toolCalls, "");
        }
    }
    record ToolResult(String toolCallId, String content, boolean isError) implements Message {
        // 兼容老调用：不传 isError 时默认成功（false）
        public ToolResult(String toolCallId, String content) {
            this(toolCallId, content, false);
        }
    }

    // 压缩记录：压缩发生的那一刻追加到账本末尾。
    // text 是摘要正文；keepLast 是"在我之前的最后几条消息保留原文"（相对计数，不怕文件里有坏行导致下标错位）。
    // 它不是对话内容，不会原样发给模型——投影时才被换成一条 User 消息。
    record Summary(String text, int keepLast) implements Message {
    }
}
/***账本里的一条记录的类型   只允许四种
 * 1.User 用户说的话
 * 2.Assistant 模型的回复，包括文本和零到多个工具调用
 * 3.ToolResult  我们程序执行完工具后的结果
 * 4.Summary  压缩记录：旧对话的摘要 + 保留段长度
 */