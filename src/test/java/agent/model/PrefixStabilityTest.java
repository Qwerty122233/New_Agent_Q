package agent.model;

import agent.core.Message;
import agent.core.ToolCall;
import agent.core.ToolSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

// 前缀字节稳定性测试（对应 wudao ADR 0004 / det-06）。
// KV cache 按请求前缀逐字节匹配；只要序列化抖动 1 个字节，整条前缀缓存就会失效。
class PrefixStabilityTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static DeepSeekClient client() {
        return new DeepSeekClient("test-key", "https://api.example.com", "deepseek-chat", 1);
    }

    private static List<ToolSpec> sampleTools() {
        return List.of(
                new ToolSpec("read_file", "read", "{\"type\":\"object\",\"properties\":{\"path\":{\"type\":\"string\"}}}"),
                new ToolSpec("glob", "find", "{\"type\":\"object\",\"properties\":{\"pattern\":{\"type\":\"string\"}}}")
        );
    }

    @Test
    void sameInputProducesByteIdenticalRequest() throws Exception {
        List<Message> messages = List.of(
                new Message.User("hello"),
                new Message.Assistant("checking", List.of(new ToolCall("c1", "read_file", "{\"path\":\"pom.xml\"}"))),
                new Message.ToolResult("c1", "<project/>")
        );
        String first = client().buildRequestBody("sys", messages, sampleTools(), true);
        String second = client().buildRequestBody("sys", messages, sampleTools(), true);
        assertEquals(first, second);
    }

    @Test
    void appendingTurnKeepsPreviousPrefixByteIdentical() throws Exception {
        List<ToolSpec> tools = sampleTools();
        List<Message> turn1 = List.of(new Message.User("first question"));
        List<Message> turn2 = List.of(
                new Message.User("first question"),
                new Message.Assistant("let me check", List.of(new ToolCall("c1", "read_file", "{\"path\":\"Main.java\"}"))),
                new Message.ToolResult("c1", "class Main {}")
        );

        JsonNode req1 = JSON.readTree(client().buildRequestBody("sys", turn1, tools, true));
        JsonNode req2 = JSON.readTree(client().buildRequestBody("sys", turn2, tools, true));

        // 顶层稳定字段：model、tools、stream_options 逐字节一致
        assertEquals(req1.path("model").toString(), req2.path("model").toString());
        assertEquals(req1.path("tools").toString(), req2.path("tools").toString());
        assertEquals(req1.path("stream_options").toString(), req2.path("stream_options").toString());

        // messages 前缀：turn1 的每一条（含 system）在 turn2 里必须逐字节不变
        JsonNode m1 = req1.path("messages");
        JsonNode m2 = req2.path("messages");
        for (int i = 0; i < m1.size(); i++) {
            assertEquals(m1.get(i).toString(), m2.get(i).toString(),
                    "message prefix drifted at index " + i);
        }
    }

    @Test
    void toolResultPrefixIgnoresIsErrorMetadata() throws Exception {
        // isError 是内部元数据，不改变发给模型的消息结构与前缀字节
        List<Message> ok = List.of(
                new Message.Assistant("", List.of(new ToolCall("c1", "read_file", "{}"))),
                new Message.ToolResult("c1", "same content", false)
        );
        List<Message> err = List.of(
                new Message.Assistant("", List.of(new ToolCall("c1", "read_file", "{}"))),
                new Message.ToolResult("c1", "same content", true)
        );
        assertEquals(
                client().buildRequestBody("sys", ok, sampleTools(), true),
                client().buildRequestBody("sys", err, sampleTools(), true));
    }
}
