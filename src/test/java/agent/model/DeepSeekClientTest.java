package agent.model;

import agent.core.Message;
import agent.core.ToolCall;
import agent.core.ToolSpec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

// 这些测试都不联网：只测请求体的拼装和响应的解析
class DeepSeekClientTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static DeepSeekClient client() {
        return new DeepSeekClient("fake-key", "https://api.deepseek.com", "deepseek-chat");
    }

    // 测什么：系统提示词总是 messages 数组的第一条
    @Test
    void systemPromptIsTheFirstMessage() throws Exception {
        String body = client().buildRequestBody("SYS", List.of(new Message.User("hi")), List.of());
        JsonNode root = JSON.readTree(body);

        assertEquals("system", root.path("messages").get(0).path("role").asText());
        assertEquals("SYS", root.path("messages").get(0).path("content").asText());
    }

    // 测什么：三种消息的角色分别转成 user/assistant/tool，ToolResult 带 tool_call_id
    @Test
    void messageRolesAreConverted() throws Exception {
        List<Message> messages = List.of(
                new Message.User("u"),
                new Message.Assistant("a", null),
                new Message.ToolResult("c1", "r"));
        String body = client().buildRequestBody("sys", messages, List.of());
        JsonNode msgs = JSON.readTree(body).path("messages");

        assertEquals("user", msgs.get(1).path("role").asText());
        assertEquals("assistant", msgs.get(2).path("role").asText());
        assertEquals("tool", msgs.get(3).path("role").asText());
        assertEquals("c1", msgs.get(3).path("tool_call_id").asText());
    }

    // 测什么：Assistant 的 toolCalls 转成 tool_calls 数组，arguments 保持原始字符串
    @Test
    void toolCallsKeepRawArguments() throws Exception {
        Message.Assistant a = new Message.Assistant("",
                List.of(new ToolCall("c1", "echo", "{\"x\":1}")));
        String body = client().buildRequestBody("sys", List.of(a), List.of());
        JsonNode calls = JSON.readTree(body).path("messages").get(1).path("tool_calls");

        JsonNode args = calls.get(0).path("function").path("arguments");
        assertTrue(args.isTextual());
        assertEquals("{\"x\":1}", args.asText());
    }

    // 测什么：schema 被解析成对象嵌入；tools 为空时没有 tools 字段
    @Test
    void toolsSchemaIsEmbeddedAsObject() throws Exception {
        ToolSpec spec = new ToolSpec("read_file", "reads", "{\"type\":\"object\"}");
        String body = client().buildRequestBody("sys", List.of(), List.of(spec));
        JsonNode root = JSON.readTree(body);

        assertTrue(root.path("tools").get(0).path("function").path("parameters").isObject());

        String noTools = client().buildRequestBody("sys", List.of(), List.of());
        assertFalse(JSON.readTree(noTools).has("tools"));
    }

    // 测什么：parseResponse 解析纯文本回复
    @Test
    void parsesPlainTextReply() throws Exception {
        Message.Assistant a = client().parseResponse(
                "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"你好\"}}]}");

        assertEquals("你好", a.content());
        assertTrue(a.toolCalls().isEmpty());
    }

    // 测什么：parseResponse 解析带工具调用的回复（content 为 null）
    @Test
    void parsesToolCallReply() throws Exception {
        String body = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":null,"
                + "\"tool_calls\":[{\"id\":\"call_1\",\"type\":\"function\","
                + "\"function\":{\"name\":\"read_file\",\"arguments\":\"{\\\"path\\\":\\\"pom.xml\\\"}\"}}]}}]}";
        Message.Assistant a = client().parseResponse(body);

        assertEquals("", a.content());
        assertEquals(1, a.toolCalls().size());
        assertEquals(new ToolCall("call_1", "read_file", "{\"path\":\"pom.xml\"}"), a.toolCalls().get(0));
    }

    @Test
    void streamRequestIncludesUsageOption() throws Exception {
        String streamBody = client().buildRequestBody("sys", List.of(), List.of(), true);
        assertTrue(JSON.readTree(streamBody).path("stream_options").path("include_usage").asBoolean());

        String nonStreamBody = client().buildRequestBody("sys", List.of(), List.of(), false);
        assertFalse(JSON.readTree(nonStreamBody).has("stream_options"));
    }

    @Test
    void parsesDeepSeekAndOpenAiStyleUsage() throws Exception {
        var ds = DeepSeekClient.parseUsage(JSON.readTree(
                "{\"prompt_tokens\":1000,\"completion_tokens\":50,\"prompt_cache_hit_tokens\":800}"));
        assertEquals(1000, ds.promptTokens());
        assertEquals(50, ds.completionTokens());
        assertEquals(800, ds.cacheHitTokens());
        assertEquals(80, ds.cacheHitPercent());

        var openai = DeepSeekClient.parseUsage(JSON.readTree(
                "{\"prompt_tokens\":200,\"completion_tokens\":40,\"prompt_tokens_details\":{\"cached_tokens\":100}}"));
        assertEquals(100, openai.cacheHitTokens());
        assertEquals(50, openai.cacheHitPercent());
    }

    @Test
    void extractsReasoningContentDelta() throws Exception {
        assertEquals("let me think", DeepSeekClient.extractReasoning(
                JSON.readTree("{\"reasoning_content\":\"let me think\",\"content\":null}")));
        assertEquals("", DeepSeekClient.extractReasoning(
                JSON.readTree("{\"content\":\"hello\"}")));
        assertEquals("", DeepSeekClient.extractReasoning(
                JSON.readTree("{\"reasoning_content\":null}")));
    }

    @Test
    void respectsReasoningReplayPolicyInRequestBody() throws Exception {
        //攒两个回复   普通回复  和  调工具的回复
        Message.Assistant plainWithReasoning = new Message.Assistant("answer", List.of(), "plain thought");
        Message.Assistant toolWithReasoning = new Message.Assistant("",
                List.of(new ToolCall("c1", "read_file", "{}")), "tool thought");
        List<Message> history = List.of(plainWithReasoning, toolWithReasoning);

        // NEVER（默认）：两条都不回放 reasoning_content，保前缀字节稳定
        DeepSeekClient never = new DeepSeekClient("k", "https://api.example.com", "m", 1,
                ModelFallback.ReasoningReplayPolicy.NEVER);
        var neverMsgs = JSON.readTree(never.buildRequestBody("sys", history, List.of())).path("messages");
        assertFalse(neverMsgs.get(1).has("reasoning_content"));
        assertFalse(neverMsgs.get(2).has("reasoning_content"));

        // TOOL_CALL_TURNS：仅带 toolCalls 的轮次回放
        DeepSeekClient toolOnly = new DeepSeekClient("k", "https://api.example.com", "m", 1,
                ModelFallback.ReasoningReplayPolicy.TOOL_CALL_TURNS);
        var toolOnlyMsgs = JSON.readTree(toolOnly.buildRequestBody("sys", history, List.of())).path("messages");
        assertFalse(toolOnlyMsgs.get(1).has("reasoning_content"));
        assertEquals("tool thought", toolOnlyMsgs.get(2).path("reasoning_content").asText());

        // ALWAYS：两条都回放
        DeepSeekClient always = new DeepSeekClient("k", "https://api.example.com", "m", 1,
                ModelFallback.ReasoningReplayPolicy.ALWAYS);
        var alwaysMsgs = JSON.readTree(always.buildRequestBody("sys", history, List.of())).path("messages");
        assertEquals("plain thought", alwaysMsgs.get(1).path("reasoning_content").asText());
        assertEquals("tool thought", alwaysMsgs.get(2).path("reasoning_content").asText());
    }
}
