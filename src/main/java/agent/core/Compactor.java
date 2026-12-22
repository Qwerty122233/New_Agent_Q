package agent.core;

import agent.model.ModelClient;

import java.util.ArrayList;
import java.util.List;

// 压缩器：把完整账本（ledger）裁剪成发给模型的投影（projection）。
// 输入不改、输出是新列表——不碰 AgentLoop.messages 本体。
//
// 阶梯：
//   L1 truncateLongToolResults  单条工具结果超长 → 截头留尾
//   L2/L3 keepRecentRounds      轮数超限 → 在 User 边界切掉旧轮次；
//                               有 summarizer 时先把切掉的部分浓缩成摘要放回头部（L2），
//                               没有或摘要失败则静默丢弃（退化为纯 L3）
//
// 注意：注入 summarizer 后 compact() 不再是纯函数——它会真实调用模型（花钱、可能失败）。
// 但异常在内部消化：压缩是尽力而为的优化，永远不能搞崩主流程。
public final class Compactor {

    // 摘要请求的 system prompt：告诉模型它看到的是一段被裁掉的旧对话，要浓缩成摘要
    private static final String SUMMARY_PROMPT = """
            你会看到一段 AI 编程助手和用户之间的旧对话。请用中文将它压缩成一段简洁的摘要，保留：
            - 用户的目标和需求
            - 已经完成的操作（改了什么文件、做了什么决定）
            - 重要的文件路径、变量名、技术细节
            - 尚未解决的问题
            直接输出摘要正文，不要加"以下是摘要"之类的开场白。""";

    private final int toolResultMaxChars;   // L1 阈值：单条工具结果超过多少字符要截断
    private final int maxRounds;            // L3 阈值：最多保留最近几轮对话（0 = 不用 L3）
    private final ModelClient summarizer;   // L2 用的模型，null = 关闭 L2（切掉的直接扔）

    public Compactor(int toolResultMaxChars, int maxRounds) {
        this(toolResultMaxChars, maxRounds, null);
    }

    public Compactor(int toolResultMaxChars, int maxRounds, ModelClient summarizer) {
        this.toolResultMaxChars = toolResultMaxChars;
        this.maxRounds = maxRounds;
        this.summarizer = summarizer;
    }

    // 主入口：先 L1 再 L2/L3，返回新列表，不修改输入
    public List<Message> compact(List<Message> ledger) {
        List<Message> result = truncateLongToolResults(ledger);
        result = keepRecentRounds(result);
        return result;
    }

    // L1：遍历每条消息，ToolResult 内容超长就换成截断版，其他消息原样保留。
    // 截断格式：头 N 字符 + "\n...[省略 X 字符]...\n" + 尾 M 字符
    // —— 头比尾重要：错误信息、文件开头通常在前面
    private List<Message> truncateLongToolResults(List<Message> messages) {
        List<Message> result = new ArrayList<>();
        for (Message message : messages) {
            if (message instanceof Message.ToolResult t && t.content().length() > toolResultMaxChars) {
                result.add(new Message.ToolResult(t.toolCallId(), truncate(t.content())));
            } else {
                result.add(message);
            }
        }
        return result;
    }

    // 截断一条超长文本：留头 2/3 + 省略提示 + 留尾 1/3。
    // 头比尾多是因为报错开头、文件前部通常更要紧；尾部留一点是为了 exit code、末尾总结这类信息。
    private String truncate(String content) {
        if (content.length() <= toolResultMaxChars) {
            return content;
        }
        int headChars = toolResultMaxChars * 2 / 3;
        int tailChars = toolResultMaxChars / 3;
        String head = content.substring(0, headChars);
        String tail = content.substring(content.length() - tailChars);
        int omitted = content.length() - headChars - tailChars;
        return head + "\n...[" + omitted + " chars omitted]...\n" + tail;
    }

    // L2/L3：消息太多时，只保留最近 maxRounds 轮，在 User 边界切。
    // 有 summarizer 时，被切掉的旧轮次先送去浓缩成摘要，摘要作为一条 User 消息放回切口处；L2
    // 没有 summarizer 或摘要失败，就静默丢弃（纯 L3 行为）。
    private List<Message> keepRecentRounds(List<Message> messages) {
        if (maxRounds <= 0) {
            return messages;   // 没启用
        }
        int cut = -1;
        int userSeen = 0;
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i) instanceof Message.User) {
                userSeen++;
                if (userSeen == maxRounds) {
                    cut = i;
                    break;
                }
            }
        }
        if (cut < 0) {
            return messages;   // 轮数不够 maxRounds，不用切
        }

        // 切口找到：dropped = [0, cut) 是要扔的旧轮次，kept = [cut, size) 是保留的最近几轮
        List<Message> dropped = messages.subList(0, cut);
        List<Message> kept = messages.subList(cut, messages.size());
        if (summarizer == null) {
            return new ArrayList<>(kept);   // L2 关闭：静默丢弃旧轮次（纯 L3）
        }

        try {
            Message.User summary = summarize(dropped);
            List<Message> result = new ArrayList<>();
            result.add(summary);            // 摘要占据切口位置
            result.addAll(kept);            // 后面接保留的最近几轮
            return result;
        } catch (Exception e) {
            // 摘要失败（网络断、模型抽风、空回复...）→ 退化成纯 L3，绝不让压缩搞崩主流程
            return new ArrayList<>(kept);
        }
    }

    // 把一段被切掉的旧对话发给模型浓缩，返回包成 User 消息的摘要。
    // 失败抛异常——由调用方（上面的 catch）兜底。
    private Message.User summarize(List<Message> dropped) throws Exception {
        Message.Assistant reply = summarizer.complete(SUMMARY_PROMPT, dropped, List.of(), chunk -> {});

        if (reply.content() == null || reply.content().isBlank()) {
            throw new IllegalStateException("summarizer returned empty content");
        }

        return new Message.User("[早前对话摘要]\n" + reply.content());
    }
}
