package agent.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

// 投影器的测试：全部用手工造的账本，不调模型。
// project 是纯函数，所以每个测试都可以精确断言输出的每一条。
class ContextProjectorTest {
    private static Message user(String text) {
        return new Message.User(text);
    }
    private static Message say(String text) {
        return new Message.Assistant(text, List.of());
    }

    // 测什么：没有 Summary 的账本原样返回（但是拷贝，不是同一个列表）
    @Test
    void noSummaryPassesThrough() {
        List<Message> ledger = List.of(user("hi"), say("hello"), user("再问"), say("答"));

        List<Message> result = ContextProjector.project(ledger);

        assertEquals(ledger, result);
        org.junit.jupiter.api.Assertions.assertNotSame(ledger, result);   // 内容相等，但不能是同一个列表对象
    }

    // 测什么：标准拼接——摘要在最前，然后是保留段，然后是 Summary 之后的消息
    @Test
    void summaryBecomesHeadOfProjection() {
        // 账本布局：
        //   [0] user("第1轮")  [1] say("答1")
        //   [2] user("第2轮")  [3] say("答2")
        //   [4] user("第3轮")  [5] say("答3")
        //   [6] Summary("早期摘要", 2)   ← 保留它前面的最后 2 条（第3轮那两条）
        //   [7] user("第4轮")  [8] say("答4")
        //
        List<Message> ledger = List.of(
                user("第1轮"), say("答1"),
                user("第2轮"), say("答2"),
                user("第3轮"), say("答3"),
                new Message.Summary("早期摘要", 2),
                user("第4轮"), say("答4"));

        List<Message> result = ContextProjector.project(ledger);

        // 期望形状：摘要(1) + 保留段(2) + Summary之后(2) = 5 条
        assertEquals(5, result.size());

        Message.User head = assertInstanceOf(Message.User.class, result.get(0));
        assertTrue(head.content().startsWith("[早前对话摘要]"));
        assertTrue(head.content().contains("早期摘要"));

        assertEquals(user("第3轮"), result.get(1));   // record 有自动 equals，直接整条比
        assertEquals(say("答3"), result.get(2));
        assertEquals(user("第4轮"), result.get(3));
        assertEquals(say("答4"), result.get(4));

        boolean hasSummary = result.stream().anyMatch(m -> m instanceof Message.Summary);
        assertFalse(hasSummary);
    }

    // 测什么：keepLast 比实际消息还多（坏行被跳过的场景），不能越界炸掉
    @Test
    void keepLastLargerThanAvailableDoesNotCrash() {
        List<Message> ledger = List.of(user("a"), new Message.Summary("摘要", 100), user("b"));

        List<Message> result = ContextProjector.project(ledger);   // keepLast=100 但前面只有 1 条，不能炸

        Message.User head = assertInstanceOf(Message.User.class, result.get(0));
        assertTrue(head.content().contains("摘要"));
        assertEquals(3, result.size());   // 摘要 + user("a") + user("b")：越界的部分按"有多少算多少"处理
        assertEquals(user("a"), result.get(1));
        assertEquals(user("b"), result.get(2));
    }

    // 测什么：keepLast=0 时，摘要后面直接接 Summary 之后的消息
    @Test
    void zeroKeepLastKeepsNothingBeforeSummary() {
        List<Message> ledger = List.of(user("a"), new Message.Summary("摘要", 0), user("b"));

        List<Message> result = ContextProjector.project(ledger);

        assertEquals(2, result.size());
        assertInstanceOf(Message.User.class, result.get(0));
        assertTrue(((Message.User) result.get(0)).content().contains("摘要"));
        assertEquals(user("b"), result.get(1));   // user("a") 被丢掉了
    }

    // 测什么：多条 Summary 只认最后一条；更早的 Summary 即使落在保留段里也被过滤
    @Test
    void earlierSummariesAreFilteredOutOfKeptSpan() {
        // 账本布局（模拟第二次压缩）。注意 keepLast=5 才会让保留段覆盖到 [1]：
        //   start = 6 - 5 = 1，保留段 = subList(1, 6) = [1][2][3][4][5]，包含 Summary₁！
        //   [0] user("第1轮")
        //   [1] Summary("第一次摘要", 4)
        //   [2] user("第2轮")  [3] say("答2")
        //   [4] user("第3轮")  [5] say("答3")
        //   [6] Summary("第二次摘要", 5)
        //   [7] user("第4轮")
        List<Message> ledger = List.of(
                user("第1轮"),
                new Message.Summary("第一次摘要", 4),
                user("第2轮"), say("答2"),
                user("第3轮"), say("答3"),
                new Message.Summary("第二次摘要", 5),
                user("第4轮"));

        List<Message> result = ContextProjector.project(ledger);

        boolean hasSummary = result.stream().anyMatch(m -> m instanceof Message.Summary);
        assertFalse(hasSummary);   // Summary₁ 落在保留段里，必须被过滤掉

        Message.User head = assertInstanceOf(Message.User.class, result.get(0));
        assertTrue(head.content().contains("第二次摘要"));
        assertFalse(head.content().contains("第一次摘要"));

        assertEquals(user("第4轮"), result.get(result.size() - 1));
        // 过滤掉 Summary₁ 后，保留段实际进来的是 [2][3][4][5] 四条：
        assertEquals(user("第2轮"), result.get(1));
        assertEquals(say("答3"), result.get(4));
    }

    // 测什么：输入账本不被修改（和 Compactor 一样的纯函数契约）
    @Test
    void inputLedgerIsNotModified() {
        List<Message> ledger = new ArrayList<>(List.of(
                user("第1轮"), say("答1"),
                new Message.Summary("摘要", 2),
                user("第2轮")));
        int sizeBefore = ledger.size();

        ContextProjector.project(ledger);

        assertEquals(sizeBefore, ledger.size());
        assertInstanceOf(Message.Summary.class, ledger.get(2));   // Summary 还在原下标
    }
}
