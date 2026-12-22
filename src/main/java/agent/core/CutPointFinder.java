package agent.core;

import java.util.List;

// 切口选择：决定压缩时"哪些送去摘要、哪些保留原文"。
// 纯函数，输入是投影（project 的结果，里面没有 Summary 记录）。
//
// 输出：保留段的起点下标（kept span start），即投影里 [cut, end) 保留原文、[0, cut) 送去摘要。
// 返回 -1 表示"没法压"：内容不够预算，或找不到合法的 User 边界。
//
// 规则：
//   1. 从后往前累加 token，攒够 keepRecentTokens 就停——保留段至少要有这么多内容
//   2. 停下的位置如果不是 User，继续往回扫到最近的 User——保留段必须以 User 开头，
//      否则 tool_call/tool_result 对被拆散（调用在摘要里、结果在保留段里），API 会报 400
//   3. 扫到头都不是 User，或切口落在 0（没什么可摘要的，压了也白压）→ 返回 -1
public final class CutPointFinder {

    private CutPointFinder() {
    }
    //算从投影的第几条开始保留原文
    public static int findKeptStart(List<Message> projection, int keepRecentTokens) {
        int acc = 0;
        int i = -1;
        for (int j = projection.size() - 1; j >= 0; j--) {
            acc += TokenCounter.estimateTokens(projection.get(j));
            if (acc >= keepRecentTokens) {
                i = j;
                break;
            }
        }
        if (i < 0) {
            return -1;   // 全部加起来都不够预算，没什么可压的
        }

        while (i >= 0 && !(projection.get(i) instanceof Message.User)) {
            i--;
        }
        if (i <= 0) {
            return -1;   // 没找到 User（i=-1），或切口在 0：[0,0) 是空的，压了白压
        }
        return i;
    }
}
