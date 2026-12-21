package agent.core;

import java.util.List;

// token 估算与压缩触发判断。两个纯函数，不调模型、没有状态。
//
// 为什么用"字符数 / 4"估算而不是真 tokenizer：
//   真 tokenizer 要引入巨大的词表依赖；pi 和 Claude Code 也都是用字符数粗估。
//   保守（往大估）比精确更重要——宁可早压缩一点，也不能让上下文真的爆了。
public final class TokenCounter {

    // 大约多少个字符算一个 token（英文 ~4，中文更少；取 4 偏保守）
    static final int CHARS_PER_TOKEN = 4;

    private TokenCounter() {
    }

    // 估算一批消息大概多少 token：每条消息按它的文本内容字符数累加，除以 4，向上取整
    public static int estimateTokens(List<Message> messages) {
        int total = 0;
        for (Message m : messages) {
            total += estimateTokens(m);
        }
        return total;
    }

    // 估算单条消息的 token：字符数 / 4 向上取整
    public static int estimateTokens(Message m) {
        int chars = charsOf(m);
        return (chars + CHARS_PER_TOKEN - 1) / CHARS_PER_TOKEN;
    }

    // 单条消息占多少字符。Summary 不算对话内容（它不会出现在投影里），按 0 计。
    private static int charsOf(Message m) {
        return switch (m) {
            case Message.User u -> u.content().length();
            case Message.Assistant a -> {
                int chars = a.content().length();
                for (ToolCall call : a.toolCalls()) {
                    chars += call.arguments().length();
                }
                yield chars;
            }
            case Message.ToolResult t -> t.content().length();
            case Message.Summary s -> 0;
        };
    }

    // 该不该压缩：上下文 token 超过"窗口减预留"就触发。
    //   contextWindow  模型窗口（deepseek-chat 是 64K token）
    //   reserveTokens  预留缓冲——压缩期间还会来新消息，不能卡着边沿转（pi 用 16384）
    public static boolean shouldCompact(int contextTokens, int contextWindow, int reserveTokens) {
        return contextTokens > contextWindow - reserveTokens;
    }
}
