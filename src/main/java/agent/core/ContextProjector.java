package agent.core;

import java.util.ArrayList;
import java.util.List;

// 投影器：把完整账本（ledger）转换成模型实际看到的消息列表（projection）。
// 纯函数：输入不改、不调模型、没有状态。
//
// 规则：
//   没有 Summary        → 原样返回
//   有 Summary（认最后一条）→ [摘要包成的 User] + [S 之前的最后 keepLast 条] + [S 之后的全部]
//
// Summary 记录本身永远不会出现在投影里——它不是对话内容，
// 漏出去会在 API 请求层触发 IllegalStateException。
public final class ContextProjector {

    // 摘要换成 User 消息时的标记前缀：告诉模型这是背景资料，不是用户的新指令
    static final String SUMMARY_PREFIX = "[早前对话摘要]\n";

    private ContextProjector() {
    }
    //把账本转化为投影
    public static List<Message> project(List<Message> ledger) {
        int summaryIndex = -1;
        for (int i = ledger.size() - 1; i >= 0; i--) {
            if (ledger.get(i) instanceof Message.Summary) {
                summaryIndex = i;
                break;
            }
        }
        if (summaryIndex < 0) {
            return new ArrayList<>(ledger);   // 没有压缩记录，原样返回（拷贝）
        }

        Message.Summary s = (Message.Summary) ledger.get(summaryIndex);
        int start = Math.max(0, summaryIndex - s.keepLast());

        List<Message> result = new ArrayList<>();
        result.add(new Message.User(SUMMARY_PREFIX + s.text()));
        for (Message m : ledger.subList(start, summaryIndex)) {
            if (!(m instanceof Message.Summary)) {
                result.add(m);
            }
        }
        result.addAll(ledger.subList(summaryIndex + 1, ledger.size()));
        return result;
    }
}
