package agent.store;

import agent.core.Message;
import agent.core.ToolCall;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SessionRepairTest {

    private static ToolCall tc(String id) {
        return new ToolCall(id, "echo", "{}");
    }

    @Test
    void leavesCompleteConversationUntouched() { //“正常情况下不乱改”——传入一段已经完整配对的对话
        List<Message> messages = List.of(
                new Message.User("hi"),
                new Message.Assistant("", List.of(tc("c1"))),
                new Message.ToolResult("c1", "ok"),
                new Message.Assistant("done", List.of())
        );
        assertEquals(messages, SessionRepair.repairOrphanedToolCalls(messages));
    }

    @Test
    void repairsSingleTrailingOrphan() {
        List<Message> messages = List.of(
                new Message.User("hi"),
                new Message.Assistant("", List.of(tc("c1")))
        );
        List<Message> expected = List.of(
                new Message.User("hi"),
                new Message.Assistant("", List.of(tc("c1"))),
                new Message.ToolResult("c1", SessionRepair.UNAVAILABLE, true)
        );
        assertEquals(expected, SessionRepair.repairOrphanedToolCalls(messages));
    }

    @Test
    void repairsOnlyMissingToolCallInBatch() {
        List<Message> messages = List.of(
                new Message.Assistant("", List.of(tc("c1"), tc("c2"))),
                new Message.ToolResult("c1", "A")
        );
        List<Message> expected = List.of(
                new Message.Assistant("", List.of(tc("c1"), tc("c2"))),
                new Message.ToolResult("c1", "A"),
                new Message.ToolResult("c2", SessionRepair.UNAVAILABLE, true)
        );
        assertEquals(expected, SessionRepair.repairOrphanedToolCalls(messages));
    }

    @Test
    void insertsSyntheticResultBeforeNextUserMessage() {
        List<Message> messages = List.of(
                new Message.User("read"),
                new Message.Assistant("", List.of(tc("c1"), tc("c2"))),
                new Message.ToolResult("c1", "A"),
                new Message.User("continue")
        );
        List<Message> expected = List.of(
                new Message.User("read"),
                new Message.Assistant("", List.of(tc("c1"), tc("c2"))),
                new Message.ToolResult("c1", "A"),
                new Message.ToolResult("c2", SessionRepair.UNAVAILABLE, true),
                new Message.User("continue")
        );
        assertEquals(expected, SessionRepair.repairOrphanedToolCalls(messages));
    }

    @Test
    void isIdempotent() {
        List<Message> messages = List.of(
                new Message.Assistant("", List.of(tc("c1"), tc("c2"))),
                new Message.ToolResult("c1", "A"),
                new Message.User("continue")
        );
        List<Message> once = SessionRepair.repairOrphanedToolCalls(messages);
        List<Message> twice = SessionRepair.repairOrphanedToolCalls(once);
        assertEquals(once, twice);
    }
}
