package agent.model;

import agent.core.Message;
import agent.core.ToolCall;
import agent.core.ToolSpec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class ScriptedModelTest {

    @Test
    void returnsScriptedRepliesInOrder() throws Exception {
        Message.Assistant first = new Message.Assistant("first", null);
        Message.Assistant second = new Message.Assistant("second", null);
        ScriptedModel model = new ScriptedModel(List.of(first, second));

        assertEquals(first, model.complete("sys", List.of(), List.of()));
        assertEquals(second, model.complete("sys", List.of(), List.of()));
        assertEquals(2, model.calls());
    }

    @Test
    void throwsWhenScriptIsExhausted() throws Exception {
        ScriptedModel model = new ScriptedModel(List.of(new Message.Assistant("only", null)));
        model.complete("sys", List.of(), List.of());

        assertThrows(IllegalStateException.class, () -> model.complete("sys", List.of(), List.of()));
    }

    @Test
    void recordsASnapshotOfWhatItReceived() throws Exception {
        ScriptedModel model = new ScriptedModel(List.of(new Message.Assistant("ok", null)));
        List<Message> input = new ArrayList<>(List.of(new Message.User("hi")));

        model.complete("sys", input, List.of());
        input.add(new Message.User("more"));

        assertEquals(1, model.received().get(0).size());
    }
}
