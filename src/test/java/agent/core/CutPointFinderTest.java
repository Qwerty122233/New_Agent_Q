package agent.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

// 切口选择的测试。手工造投影，每条消息的长度用 "x".repeat(n) 精确控制。
// 记住换算：4 字符 = 1 token（向上取整）。
class CutPointFinderTest {

    private static Message user(String text) {
        return new Message.User(text);
    }

    private static Message say(String text) {
        return new Message.Assistant(text, List.of());
    }

    // 造一轮带工具的对话：user + assistant(带调用) + toolResult + assistant
    private static List<Message> toolRound(String q, String callId, int outputChars) {
        return List.of(
                user(q),
                new Message.Assistant("", List.of(new ToolCall(callId, "shell", "{}"))),
                new Message.ToolResult(callId, "x".repeat(outputChars)),
                say("done"));
    }

    // 测什么：基本场景——攒够预算就停，切口落在 User 上
    @Test
    void cutAtUserBoundary() {
        // 投影布局（每条 40 字符 = 10 token，预算 keepRecentTokens=20）：
        //   [0] user(40)  [1] say(40)  [2] user(40)  [3] say(40)  [4] user(40)  [5] say(40)
        // 从后往前：[5]=10token, [4]=20token 攒够 → 停在 [4]，它正好是 User
        //
        String forty = "x".repeat(40);
        List<Message> projection = List.of(
                user(forty), say(forty),
                user(forty), say(forty),
                user(forty), say(forty));

        assertEquals(4, CutPointFinder.findKeptStart(projection, 20));
    }

    // 测什么：停下的位置不是 User 时，往回对齐到这一轮的开头，不拆 tool 对
    @Test
    void cutAlignsBackwardToRoundStart() {
        // 两轮带工具的对话，括号里是估算 token（字符数/4 向上取整），预算 20：
        //   [0] user "读一下 pom.xml"(11字符=3)   [1] assistant 调用 c1(参数18字符=5)
        //   [2] toolResult c1(400字符=100)        [3] say "有两个依赖"(5字符=2)
        //   [4] user "把 Jackson 升到 2.18"(17=5) [5] assistant 调用 c2(参数60字符=15)
        //   [6] toolResult c2(21字符=6)           [7] say "改好了"(3字符=1)
        // 从后往前攒：[7]=1, [6]=7, [5]=22 ≥ 20 → 停在 [5]（Assistant，带着 c2 调用，不能在这切）
        // 往回对齐：[5] 不是 User，[4] 是 User → 返回 4
        List<Message> projection = List.of(
                user("读一下 pom.xml"),
                new Message.Assistant("", List.of(new ToolCall("c1", "read_file", "{\"path\":\"pom.xml\"}"))),
                new Message.ToolResult("c1", "x".repeat(400)),
                say("有两个依赖"),
                user("把 Jackson 升到 2.18"),
                new Message.Assistant("", List.of(new ToolCall("c2", "edit", "y".repeat(60)))),
                new Message.ToolResult("c2", "replaced 1 occurrence"),
                say("改好了"));

        int cut = CutPointFinder.findKeptStart(projection, 20);

        assertEquals(4, cut);
        assertInstanceOf(Message.User.class, projection.get(cut));   // 切口必须落在 User 上

        // 保留段 [cut, 末尾) 里每个 ToolResult 都能在同一段里找到对应的调用——tool 对没被拆开
        List<Message> kept = projection.subList(cut, projection.size());
        for (Message m : kept) {
            if (m instanceof Message.ToolResult t) {
                boolean paired = kept.stream()
                        .filter(x -> x instanceof Message.Assistant)
                        .flatMap(x -> ((Message.Assistant) x).toolCalls().stream())
                        .anyMatch(call -> call.id().equals(t.toolCallId()));
                assertTrue(paired, "tool result " + t.toolCallId() + " lost its call");
            }
        }
    }

    // 测什么：总内容都不够预算 → -1
    @Test
    void notEnoughContentReturnsMinusOne() {
        List<Message> projection = List.of(user("hi"), say("hello"));   // 共约 3 token，远低于预算 100

        assertEquals(-1, CutPointFinder.findKeptStart(projection, 100));
    }

    // 测什么：切口算出来是 0 → -1（压了也白压）
    @Test
    void cutAtZeroReturnsMinusOne() {
        // 和 TODO 5 同一份投影（token：[0]=3 [1]=5 [2]=100 [3]=2 [4]=5 [5]=15 [6]=6 [7]=1）
        List<Message> projection = List.of(
                user("读一下 pom.xml"),
                new Message.Assistant("", List.of(new ToolCall("c1", "read_file", "{\"path\":\"pom.xml\"}"))),
                new Message.ToolResult("c1", "x".repeat(400)),
                say("有两个依赖"),
                user("把 Jackson 升到 2.18"),
                new Message.Assistant("", List.of(new ToolCall("c2", "edit", "y".repeat(60)))),
                new Message.ToolResult("c2", "replaced 1 occurrence"),
                say("改好了"));
        // 预算 30：攒到 [3] 时 acc=29 还差 1，再加 [2] 的 100 冲到 129，停在 [2]；
        // 往回对齐 [2]→[1]→[0]，切口为 0，没东西可摘要 → -1
        assertEquals(-1, CutPointFinder.findKeptStart(projection, 30));

        // "悬崖"：累计到 [4] 是 27 token。预算 27 刚好停在 [4]（User）→ 4；
        // 预算 28 在 [4] 处还差 1，要继续吃进 [3]、[2]，最终对齐回 0 → -1
        assertEquals(4, CutPointFinder.findKeptStart(projection, 27));
        assertEquals(-1, CutPointFinder.findKeptStart(projection, 28));
    }
}
