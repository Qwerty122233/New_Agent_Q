package agent.core;

import agent.model.ModelClient;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SidecarAuditorTest {

    @Test
    void redLine_onlySendsToolAndArgumentsWithFixedPrompt() {
        List<Message> auditorInput = SidecarAuditor.buildAuditorMessages(
                new ToolCall("c1", "shell", "{\"command\":\"rm -rf /\"}"));

        assertEquals(1, auditorInput.size());
        Message.User msg = (Message.User) auditorInput.get(0);
        assertTrue(msg.content().contains("\"tool\":\"shell\""));
        assertTrue(msg.content().contains("rm -rf /"));
        assertFalse(msg.content().contains("system"));
    }

    @Test
    void failsClosedWhenAuditorErrorsOrRepliesGarbage() {
        ModelClient failing = (sys, msgs, tools) -> {
            throw new RuntimeException("timeout");
        };
        assertEquals(SidecarAuditor.Risk.HIGH,
                new SidecarAuditor(failing).assess(new ToolCall("c1", "shell", "{}")));

        ModelClient garbage = (sys, msgs, tools) -> new Message.Assistant("maybe safe?", List.of());
        assertEquals(SidecarAuditor.Risk.HIGH,
                new SidecarAuditor(garbage).assess(new ToolCall("c1", "shell", "{}")));

        ModelClient low = (sys, msgs, tools) -> new Message.Assistant("LOW", List.of());
        assertEquals(SidecarAuditor.Risk.LOW,
                new SidecarAuditor(low).assess(new ToolCall("c1", "read_file", "{}")));
    }
}
