package agent.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;

import org.junit.jupiter.api.Test;

class TokenCounterTest {

    // 测什么：纯文本消息的估算是 字符数/4 向上取整
    @Test
    void plainTextEstimateIsCharsOverFour() {
        assertEquals(10, TokenCounter.estimateTokens(List.of(new Message.User("x".repeat(40)))));
        assertEquals(11, TokenCounter.estimateTokens(List.of(new Message.User("x".repeat(41)))));
    }

    // 测什么：Assistant 的工具调用参数也算字符
    @Test
    void toolCallArgumentsAreCounted() {
        Message.Assistant withCall = new Message.Assistant("x".repeat(10),
                List.of(new ToolCall("c1", "write_file", "y".repeat(30))));

        assertEquals(10, TokenCounter.estimateTokens(List.of(withCall)));   // (10+30)/4 = 10
    }

    // 测什么：Summary 不计入（它不是对话内容）
    @Test
    void summaryIsNotCounted() {
        assertEquals(0, TokenCounter.estimateTokens(List.of(new Message.Summary("x".repeat(1000), 8))));
    }

    // 测什么：多条消息累加
    @Test
    void multipleMessagesAddUp() {
        List<Message> messages = List.of(
                new Message.User("x".repeat(20)),
                new Message.Assistant("y".repeat(20), List.of()));

        assertEquals(10, TokenCounter.estimateTokens(messages));   // (20+20)/4 = 10
    }

    // 测什么：触发条件——超过"窗口-预留"返回 true，不超过 false
    @Test
    void shouldCompactTriggersOverThreshold() {
        // contextWindow=1000, reserveTokens=100 → 触发线 900，条件是严格大于
        assertFalse(TokenCounter.shouldCompact(899, 1000, 100));   // 差 1 没到
        assertFalse(TokenCounter.shouldCompact(900, 1000, 100));   // 压线不算超（> 不是 >=）
        assertTrue(TokenCounter.shouldCompact(901, 1000, 100));    // 刚超
    }
}
