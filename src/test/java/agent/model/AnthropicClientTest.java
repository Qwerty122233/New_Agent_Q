package agent.model;

import agent.core.Message;
import agent.core.ModelUsage;
import agent.core.ToolCall;
import agent.core.ToolSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnthropicClientTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void buildsAnthropicRequestBodyWithSystemToolsAndMergedToolResults() throws Exception {
        AnthropicClient client = new AnthropicClient("sk-ant-test", "https://api.anthropic.com", "claude-sonnet-4-20250514", 4096);
        List<Message> messages = List.of(
                new Message.User("读文件"),
                new Message.Assistant("我来读两个文件", List.of(
                        new ToolCall("c1", "read_file", "{\"path\":\"a.txt\"}"),
                        new ToolCall("c2", "read_file", "{\"path\":\"b.txt\"}")
                )),
                new Message.ToolResult("c1", "aaa", false),
                new Message.ToolResult("c2", "boom", true)
        );
        List<ToolSpec> tools = List.of(new ToolSpec(
                "read_file",
                "Read a file",
                "{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"}}}"));

        String raw = client.buildRequestBody("You are helpful.", messages, tools, true);
        JsonNode root = JSON.readTree(raw);

        assertEquals("claude-sonnet-4-20250514", root.path("model").asText());
        assertEquals(4096, root.path("max_tokens").asInt());
        assertTrue(root.path("stream").asBoolean());
        assertEquals("You are helpful.", root.path("system").asText());

        // tool 使用 input_schema，而非 OpenAI 的 function.parameters
        assertEquals("read_file", root.path("tools").path(0).path("name").asText());
        assertTrue(root.path("tools").path(0).has("input_schema"));

        // 连续两条 ToolResult 必须合并进同一个 user message 的 content 数组
        JsonNode msgs = root.path("messages");
        assertEquals(3, msgs.size());
        JsonNode toolTurn = msgs.path(2);
        assertEquals("user", toolTurn.path("role").asText());
        assertEquals(2, toolTurn.path("content").size());
        assertEquals("tool_result", toolTurn.path("content").path(0).path("type").asText());
        assertEquals("c1", toolTurn.path("content").path(0).path("tool_use_id").asText());
        assertEquals(true, toolTurn.path("content").path(1).path("is_error").asBoolean());
    }

    @Test
    void parsesNonStreamingResponseWithTextThinkingAndToolUse() throws Exception {
        AnthropicClient client = new AnthropicClient("sk-ant-test", "https://api.anthropic.com", "claude-sonnet-4-20250514");
        String body = """
                {
                  "content": [
                    {"type": "thinking", "thinking": "先看 pom.xml"},
                    {"type": "text", "text": "好的，我来读取。"},
                    {"type": "tool_use", "id": "tu_1", "name": "read_file", "input": {"path": "pom.xml"}}
                  ]
                }
                """;
        Message.Assistant reply = client.parseResponse(body);
        assertEquals("好的，我来读取。", reply.content());
        assertEquals("先看 pom.xml", reply.reasoningContent());
        assertEquals(1, reply.toolCalls().size());
        assertEquals("tu_1", reply.toolCalls().get(0).id());
        assertEquals("read_file", reply.toolCalls().get(0).name());
        assertEquals("{\"path\":\"pom.xml\"}", reply.toolCalls().get(0).arguments());
    }

    @Test
    void parsesSseStreamTextThinkingToolUseAndUsage() throws Exception {
        AnthropicClient client = new AnthropicClient("sk-ant-test", "https://api.anthropic.com", "claude-sonnet-4-20250514");
        String sse = String.join("\n",
                "event: message_start",
                "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":100,\"cache_read_input_tokens\":40}}}",
                "event: content_block_delta",
                "data: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"嗯\"}}",
                "event: content_block_delta",
                "data: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"text_delta\",\"text\":\"你好\"}}",
                "event: content_block_start",
                "data: {\"type\":\"content_block_start\",\"index\":2,\"content_block\":{\"type\":\"tool_use\",\"id\":\"tu_2\",\"name\":\"glob\"}}",
                "event: content_block_delta",
                "data: {\"type\":\"content_block_delta\",\"index\":2,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"pattern\\\":\"}}",
                "event: content_block_delta",
                "data: {\"type\":\"content_block_delta\",\"index\":2,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"\\\"*.java\\\"}\"}}",
                "event: message_delta",
                "data: {\"type\":\"message_delta\",\"usage\":{\"output_tokens\":25}}",
                "event: message_stop",
                "data: {\"type\":\"message_stop\"}"
        );

        StringBuilder texts = new StringBuilder();
        StringBuilder thoughts = new StringBuilder();
        AtomicReference<ModelUsage> usageRef = new AtomicReference<>();

        Message.Assistant reply = client.parseSse(
                new ByteArrayInputStream(sse.getBytes(StandardCharsets.UTF_8)),
                texts::append,
                usageRef::set,
                thoughts::append);

        assertEquals("你好", texts.toString());
        assertEquals("嗯", thoughts.toString());
        assertEquals("你好", reply.content());
        assertEquals("嗯", reply.reasoningContent());
        assertEquals(1, reply.toolCalls().size());
        assertEquals("{\"pattern\":\"*.java\"}", reply.toolCalls().get(0).arguments());
        assertEquals(100, usageRef.get().promptTokens());
        assertEquals(25, usageRef.get().completionTokens());
        assertEquals(40, usageRef.get().cacheHitTokens());
    }
}
