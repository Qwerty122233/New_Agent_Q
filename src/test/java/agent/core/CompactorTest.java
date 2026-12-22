package agent.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class CompactorTest {

    // ---------- 小工具：快速造消息 ----------

    private static Message user(String text) {
        return new Message.User(text);
    }

    private static Message say(String text) {
        return new Message.Assistant(text, List.of());
    }

    // 造"一轮带工具的对话"：User + Assistant(带调用) + ToolResult + Assistant(回答)
    private static List<Message> toolRound(String question, String callId, String toolOutput) {
        return List.of(
                user(question),
                new Message.Assistant("", List.of(new ToolCall(callId, "shell", "{}"))),
                new Message.ToolResult(callId, toolOutput),
                say("done"));
    }

    // ---------- L1 截断 ----------

    // 测什么：超长 ToolResult 被截断，含省略提示，toolCallId 不变；短的和其他类型不动
    @Test
    void longToolResultIsTruncated() {
        Compactor compactor = new Compactor(100, 0);   // L1 阈值 100 字符，L3 不启用

        Message longResult = new Message.ToolResult("c1", "x".repeat(500));
        List<Message> truncated = compactor.compact(List.of(longResult));

        assertEquals(1, truncated.size());//检验消息数量不变  还是一条
        Message.ToolResult t = assertInstanceOf(Message.ToolResult.class, truncated.get(0));
        assertEquals("c1", t.toolCallId());
        assertTrue(t.content().contains("chars omitted"));
        assertTrue(t.content().length() < 500);
        Message shortResult = new Message.ToolResult("c2", "x".repeat(50));
        Message question = user("hi");
        List<Message> untouched = compactor.compact(List.of(question, shortResult));
        assertEquals(question, untouched.get(0));
        assertEquals(shortResult, untouched.get(1));
    }

    // 测什么：content 正好是阈值长度时不截断（边界值）
    @Test
    void exactThresholdIsNotTruncated() {
        Compactor compactor = new Compactor(100, 0);
        Message exact = new Message.ToolResult("c1", "x".repeat(100));
        List<Message> result = compactor.compact(List.of(exact));
        assertEquals(exact, result.get(0));
    }

    // ---------- L3 轮次保留 ----------

    // 测什么：maxRounds=2 时只保留最近 2 轮，最老的被丢
    @Test
    void keepsOnlyRecentRounds() {
        Compactor compactor = new Compactor(1000, 2);
        List<Message> history = new java.util.ArrayList<>();
        history.add(user("第一轮"));
        history.add(say("回答一"));
        history.addAll(toolRound("第二轮", "c1", "output2"));
        history.addAll(toolRound("第三轮", "c2", "output3"));
        List<Message> result = compactor.compact(history);
        assertInstanceOf(Message.User.class, result.get(0));
        List<String> questions = result.stream()
                .filter(m -> m instanceof Message.User)
                .map(m -> ((Message.User) m).content())
                .toList();
        assertEquals(List.of("第二轮", "第三轮"), questions);
        for (Message m : result) {
            if (m instanceof Message.ToolResult t) {
                boolean paired = result.stream()
                        .filter(x -> x instanceof Message.Assistant)
                        .map(x -> (Message.Assistant) x)
                        .flatMap(a -> a.toolCalls().stream())
                        .anyMatch(call -> call.id().equals(t.toolCallId()));
                assertTrue(paired, "tool result " + t.toolCallId() + " has no matching call");
            }
        }
    }

    // 测什么：User 总数不够 maxRounds，原样返回不压缩
    @Test
    void shortHistoryIsUntouched() {
        Compactor compactor = new Compactor(1000, 5);
        List<Message> history = List.of(user("hi"), say("hello"), user("再问"), say("答"));
        assertEquals(history, compactor.compact(history));
    }

    // 测什么：maxRounds=0（不启用 L3）时无论多长都不动
    @Test
    void zeroMaxRoundsDisablesL3() {
        Compactor compactor = new Compactor(1000, 0);
        List<Message> history = new java.util.ArrayList<>();
        for (int i = 0; i < 10; i++) {
            history.add(user("第" + i + "轮"));
            history.add(say("回答" + i));
        }

        assertEquals(history, compactor.compact(history));
    }

    // 测什么：输入列表不被修改（纯函数契约——账本不能被碰）
    @Test
    void inputListIsNotModified() {
        Compactor compactor = new Compactor(100, 2);
        List<Message> history = new java.util.ArrayList<>();
        history.addAll(toolRound("第一轮", "c1", "x".repeat(500)));
        history.addAll(toolRound("第二轮", "c2", "out"));
        history.addAll(toolRound("第三轮", "c3", "out"));
        int sizeBefore = history.size();
        compactor.compact(history);
        assertEquals(sizeBefore, history.size());
        assertEquals(12, history.size());
        Message.ToolResult first = assertInstanceOf(Message.ToolResult.class, history.get(2));
        assertEquals(500, first.content().length());
    }

}
