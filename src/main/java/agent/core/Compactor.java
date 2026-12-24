package agent.core;

import java.util.ArrayList;
import java.util.List;

// 压缩器：把完整账本（ledger）裁剪成发给模型的投影（projection）。
// 输入不改、输出是新列表——不碰 AgentLoop.messages 本体。
//
// 阶梯（纯机械、不调模型）：
//   L1 truncateLongToolResults  单条工具结果超长 → 截头留尾
//   L3 keepRecentRounds         轮数超限 → 在 User 边界切掉旧轮次，静默丢弃
//
// 摘要压缩不在这里——那是 Summarizer + 事件式压缩的职责（AgentLoop 接线）。
// 这个类只管"大小"，不管"语义"，因此 compact() 永远是纯函数。
public final class Compactor {

    private final int toolResultMaxChars;   // L1 阈值：单条工具结果超过多少字符要截断
    private final int maxRounds;            // L3 阈值：最多保留最近几轮对话（0 = 不用 L3）

    public Compactor(int toolResultMaxChars, int maxRounds) {
        this.toolResultMaxChars = toolResultMaxChars;
        this.maxRounds = maxRounds;
    }

    // 主入口：先 L1 再 L3，返回新列表，不修改输入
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
                result.add(new Message.ToolResult(t.toolCallId(), truncate(t.content()), t.isError()));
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

    // L3：消息太多时，只保留最近 maxRounds 轮，在 User 边界切，旧轮次静默丢弃。
    // 这是兜底保险（事件式压缩连续失败时防止爆窗），不是常规压缩手段——
    // 丢掉的轮次没有摘要，信息永久丢失，所以 maxRounds 应该设得足够大，正常永远不该触发。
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

        // 切口找到：[0, cut) 是要扔的旧轮次，[cut, size) 是保留的最近几轮
        return new ArrayList<>(messages.subList(cut, messages.size()));
    }
}
