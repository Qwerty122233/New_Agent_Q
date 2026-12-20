package agent.core;

import agent.model.ModelClient;
import agent.model.ScriptedModel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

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

    // ---------- L2 摘要压缩 ----------
    // summarizer 用 ScriptedModel 假扮：剧本里放什么"摘要"，它就返回什么，免费且秒回。

    // 造一个永远抛异常的模型——模拟摘要调用失败（网络断、限流...）
    private static ModelClient throwingModel() {
        return new ModelClient() {
            @Override
            public Message.Assistant complete(String systemPrompt, List<Message> messages, List<ToolSpec> tools) {
                throw new RuntimeException("boom");
            }
        };
    }

    // 造 3 轮带工具的对话（共 12 条消息），配 maxRounds=2 时第一轮会被切掉
    private static List<Message> threeRounds() {
        List<Message> history = new java.util.ArrayList<>();
        history.addAll(toolRound("第一轮", "c1", "out1"));
        history.addAll(toolRound("第二轮", "c2", "out2"));
        history.addAll(toolRound("第三轮", "c3", "out3"));
        return history;
    }

    // 测什么：核心路径——被切掉的第一轮浓缩成摘要放在头部，而不是静默消失
    @Test
    void oldRoundsAreSummarizedNotDropped() {
        ScriptedModel summarizer = new ScriptedModel(List.of(
                new Message.Assistant("用户第一轮问了些事，助手完成了。", List.of())));

        Compactor compactor = new Compactor(1000, 2, summarizer);//第三个参数是用来压缩摘要的模型
        List<Message> result = compactor.compact(threeRounds());
        //ScriptedModel 是测试用的，摘要内容是剧本写死的
        Message.User head = assertInstanceOf(Message.User.class, result.get(0));
        assertTrue(head.content().startsWith("[早前对话摘要]"));
        assertTrue(head.content().contains("用户第一轮问了些事，助手完成了。"));
        assertEquals(1, summarizer.calls());

        List<String> questions = result.stream()
                .filter(m -> m instanceof Message.User)
                .map(m -> ((Message.User) m).content())
                .toList();
        assertTrue(questions.stream().anyMatch(q -> q.equals("第二轮")));
        assertTrue(questions.stream().anyMatch(q -> q.equals("第三轮")));
    }

    // 测什么：summarizer 看到的恰好是被切掉的第一轮——不多不少
    @Test
    void summarizerSeesExactlyTheDroppedRounds() {
        ScriptedModel summarizer = new ScriptedModel(List.of(new Message.Assistant("摘要", List.of())));

        Compactor compactor = new Compactor(1000, 2, summarizer);
        compactor.compact(threeRounds());

        List<Message> seen = summarizer.received().get(0);
        assertEquals(4, seen.size());

        Message.User first = assertInstanceOf(Message.User.class, seen.get(0));
        assertEquals("第一轮", first.content());

        boolean mentionsRoundTwo = seen.stream()
                .filter(m -> m instanceof Message.User)
                .map(m -> ((Message.User) m).content())
                .anyMatch(q -> q.contains("第二轮"));
        assertFalse(mentionsRoundTwo);
    }

    // 测什么（最重要）：摘要调用炸了整个压缩不能崩——退化成静默裁剪
    @Test
    void summarizeFailureFallsBackToPlainDrop() {
        Compactor compactor = new Compactor(1000, 2, throwingModel());
        List<Message> result = compactor.compact(threeRounds());   // 不抛异常就算过了第一关

        Message.User head = assertInstanceOf(Message.User.class, result.get(0));
        assertEquals("第二轮", head.content());

        boolean hasSummary = result.stream()
                .filter(m -> m instanceof Message.User)
                .map(m -> ((Message.User) m).content())
                .anyMatch(c -> c.contains("[早前对话摘要]"));
        assertFalse(hasSummary);
    }

    // 测什么：模型返回空 content（null）也按失败处理，走兜底
    @Test
    void emptySummaryFallsBack() {
        ScriptedModel summarizer = new ScriptedModel(List.of(new Message.Assistant(null, List.of())));
        Compactor compactor = new Compactor(1000, 2, summarizer);

        List<Message> result = compactor.compact(threeRounds());

        boolean hasSummary = result.stream()
                .filter(m -> m instanceof Message.User)
                .map(m -> ((Message.User) m).content())
                .anyMatch(c -> c.contains("[早前对话摘要]"));
        assertFalse(hasSummary);

        Message.User head = assertInstanceOf(Message.User.class, result.get(0));
        assertEquals("第二轮", head.content());
    }

    // 测什么：maxRounds 不超限时根本不触发摘要——不多花一分冤枉钱
    @Test
    void noSummarizeWhenHistoryShort() {
        ScriptedModel summarizer = new ScriptedModel(List.of(new Message.Assistant("摘要", List.of())));

        Compactor compactor = new Compactor(1000, 5, summarizer);
        List<Message> history = List.of(user("hi"), say("hello"), user("再问"), say("答"));

        assertEquals(history, compactor.compact(history));
        assertEquals(0, summarizer.calls());
    }
}
