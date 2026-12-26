package agent.model;

import agent.core.Message;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ModelFallbackTest {

    @Test
    void fallsBackToSecondaryModelOnFailure() throws Exception {
        ModelClient primary = (sys, msgs, tools) -> {
            throw new RuntimeException("429 rate limited");
        };
        ModelClient backup = (sys, msgs, tools) -> new Message.Assistant("from backup", List.of());

        ModelFallback fallback = new ModelFallback(List.of(primary, backup));
        Message.Assistant reply = fallback.complete("sys", List.of(), List.of());

        assertEquals("from backup", reply.content());
        assertEquals(ModelFallback.ReasoningReplayPolicy.NEVER, fallback.replayPolicy());
    }

    @Test
    void throwsLastErrorWhenAllModelsFail() {
        ModelClient m1 = (sys, msgs, tools) -> {
            throw new IllegalStateException("err1");
        };
        ModelClient m2 = (sys, msgs, tools) -> {
            throw new IllegalStateException("err2");
        };
        ModelFallback fallback = new ModelFallback(List.of(m1, m2));
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> fallback.complete("sys", List.of(), List.of()));
        assertEquals("err2", ex.getMessage());
    }
}
