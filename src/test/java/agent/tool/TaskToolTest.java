package agent.tool;

import agent.core.Message;
import agent.core.ToolCall;
import agent.core.ToolSpec;
import agent.model.ModelClient;
import agent.model.ScriptedModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaskToolTest {

    private static Tool fakeTool(String name, boolean readOnly) {
        return new Tool() {
            public ToolSpec spec() {
                return new ToolSpec(name, "fake", "{}");
            }

            public String execute(String argumentsJson) {
                return "out:" + name;
            }

            @Override
            public boolean readOnly() {
                return readOnly;
            }
        };
    }

    @Test
    void runsChildLoopAndReturnsFinalSummary() throws Exception {
        ScriptedModel model = new ScriptedModel(List.of(
                new Message.Assistant("", List.of(new ToolCall("c1", "read_file", "{}"))),
                new Message.Assistant("summary result", List.of())
        ));
        TaskTool task = new TaskTool(model, List.of(fakeTool("read_file", true)), 5);

        String result = task.execute("{\"prompt\":\"find X\"}");

        assertEquals("summary result", result);
        assertEquals(2, model.calls());
    }

    @Test
    void filtersOutNestedTaskToolAndWriteTools() throws Exception {
        List<ToolSpec> seenSpecs = new ArrayList<>();
        ModelClient capturing = (sys, msgs, tools) -> {
            seenSpecs.addAll(tools);
            return new Message.Assistant("ok", List.of());
        };
        TaskTool dummyNested = new TaskTool(capturing, List.of(), 2);
        List<Tool> mixed = List.of(
                fakeTool("read_file", true),
                fakeTool("write_file", false),
                dummyNested
        );

        TaskTool task = new TaskTool(capturing, mixed, 3);
        task.execute("{\"prompt\":\"inspect\"}");

        List<String> names = seenSpecs.stream().map(ToolSpec::name).toList();
        assertEquals(List.of("read_file"), names);
        assertFalse(names.contains("task"));
        assertFalse(names.contains("write_file"));
    }

    @Test
    void reportsMaxTurnsGracefully() throws Exception {
        ScriptedModel model = new ScriptedModel(List.of(
                new Message.Assistant("still working", List.of(new ToolCall("c1", "read_file", "{}")))
        ));
        TaskTool task = new TaskTool(model, List.of(fakeTool("read_file", true)), 1);

        String result = task.execute("{\"prompt\":\"dig deep\"}");

        assertTrue(result.contains("[sub-agent reached max turns]"));
        assertTrue(result.contains("still working"));
    }
}
