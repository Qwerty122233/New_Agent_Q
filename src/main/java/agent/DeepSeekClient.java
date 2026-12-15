package agent;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

// 非流式版本：一次请求拿到完整回复。流式（SSE）是里程碑 2 的内容
public final class DeepSeekClient implements ModelClient {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final String apiKey;
    private final String baseUrl; //https://api.deepseek.com
    private final String model;  //例如 deepseek-chat
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();
    public DeepSeekClient(String apiKey, String baseUrl, String model) {
        this.apiKey = apiKey;
        this.baseUrl = baseUrl;
        this.model = model;
    }
    @Override
    public Message.Assistant complete(String systemPrompt, List<Message> messages, List<ToolSpec> tools) throws Exception {
        String body = buildRequestBody(systemPrompt, messages, tools);
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
                .timeout(Duration.ofMinutes(2))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() >= 400) {
            String error = response.body();
            throw new IllegalStateException("API error " + response.statusCode() + ": "
                    + error.substring(0, Math.min(500, error.length())));
        }
        return parseResponse(response.body());
    }

    // 包私有方法，不联网也能测：把消息列表和工具列表拼成 API 要的 JSON 字符串
    String buildRequestBody(String systemPrompt, List<Message> messages, List<ToolSpec> tools) throws Exception {
        ObjectNode root = JSON.createObjectNode();
        root.put("model", model);

        ArrayNode msgs = root.putArray("messages");
        ObjectNode system = msgs.addObject();
        system.put("role", "system");
        system.put("content", systemPrompt);

        for (Message message : messages) {
            ObjectNode m = msgs.addObject();
            switch (message) {
                case Message.User u -> {
                    m.put("role", "user");
                    m.put("content", u.content());
                }
                case Message.Assistant a -> {
                    m.put("role", "assistant");
                    m.put("content", a.content());
                    if (!a.toolCalls().isEmpty()) {
                        ArrayNode calls = m.putArray("tool_calls");
                        for (ToolCall call : a.toolCalls()) {
                            ObjectNode c = calls.addObject();
                            c.put("id", call.id());
                            c.put("type", "function");
                            ObjectNode fn = c.putObject("function");
                            fn.put("name", call.name());
                            fn.put("arguments", call.arguments());
                        }
                    }
                }
                case Message.ToolResult t -> {
                    m.put("role", "tool");
                    m.put("tool_call_id", t.toolCallId());
                    m.put("content", t.content());
                }
            }
        }

        if (!tools.isEmpty()) {
            ArrayNode arr = root.putArray("tools");
            for (ToolSpec tool : tools) {
                ObjectNode t = arr.addObject();
                t.put("type", "function");
                ObjectNode fn = t.putObject("function");
                fn.put("name", tool.name());
                fn.put("description", tool.description());
                fn.set("parameters", JSON.readTree(tool.parametersSchema()));
            }
        }
        return JSON.writeValueAsString(root);
    }

    // 包私有方法，不联网也能测：把 API 的响应 JSON 解析成 Message.Assistant
    Message.Assistant parseResponse(String body) throws Exception {
        JsonNode root = JSON.readTree(body);
        JsonNode message = root.path("choices").path(0).path("message");
        String content = message.path("content").isTextual() ? message.path("content").asText() : null;
        List<ToolCall> toolCalls = new ArrayList<>();
        for (JsonNode call : message.path("tool_calls")) {
            JsonNode fn = call.path("function");
            toolCalls.add(new ToolCall(
                    call.path("id").asText(),
                    fn.path("name").asText(),
                    fn.path("arguments").asText()));
        }
        return new Message.Assistant(content, toolCalls);
    }

    /**
     * 先看系统环境变量"AGENT_API_KEY" 没有再读当前目录的.env文件，都没有就抛异常。这样密钥不会出现在代码
     * 也不会被提交到git中
     * @return
     */
    public static DeepSeekClient fromEnv() {
        String key = System.getenv("AGENT_API_KEY");
        if (key == null || key.isBlank()) {
            Path envFile = Path.of(".env");
            if (Files.isRegularFile(envFile)) {
                try {
                    for (String line : Files.readAllLines(envFile)) {
                        if (line.startsWith("AGENT_API_KEY=")) {
                            key = line.substring("AGENT_API_KEY=".length()).trim();
                            break;
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        }
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("AGENT_API_KEY not set");
        }
        return new DeepSeekClient(key, "https://api.deepseek.com", "deepseek-chat");
    }
}
