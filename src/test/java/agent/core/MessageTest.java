package agent.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class MessageTest {

    @Test
    void assistantToolCallsAreAnImmutableCopy() {
        List<ToolCall> calls = new ArrayList<>();
        calls.add(new ToolCall("c1", "read_file", "{\"path\":\"pom.xml\"}"));
        Message.Assistant assistant = new Message.Assistant(null, calls);

        calls.add(new ToolCall("c2", "shell", "{}"));

        assertEquals("", assistant.content());
        assertEquals(1, assistant.toolCalls().size());
        assertThrows(UnsupportedOperationException.class,
                () -> assistant.toolCalls().add(new ToolCall("c3", "shell", "{}")));
    }

    @Test
    void switchCoversEveryMessageKindWithoutDefault() {
        assertEquals("user", kind(new Message.User("hi")));
        assertEquals("assistant", kind(new Message.Assistant("ok", null)));
        assertEquals("tool", kind(new Message.ToolResult("c1", "done")));
        assertEquals("summary", kind(new Message.Summary("摘要", 8)));
    }

    private static String kind(Message message) {
        return switch (message) {
            case Message.User u -> "user";
            case Message.Assistant a -> "assistant";
            case Message.ToolResult t -> "tool";
            case Message.Summary s -> "summary";
        };
    }
}
