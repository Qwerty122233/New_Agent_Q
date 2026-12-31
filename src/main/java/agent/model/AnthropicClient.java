package agent.model;

import agent.core.Message;
import agent.core.ModelUsage;
import agent.core.ToolCall;
import agent.core.ToolSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

// Anthropic Messages API（/v1/messages）适配器骨架。
// 异构协议同样实现 ModelClient 接口——上层 AgentLoop 一行不用改就能切到 Claude。
// 和 OpenAI / DeepSeek 兼容协议的 4 个核心差异：
//   1. 鉴权头：x-api-key + anthropic-version（不是 Authorization: Bearer）
//   2. 系统提示词：顶层 system 字段（不是 messages 里的 role=system）
//   3. 工具协议：input_schema / tool_use / tool_result（且连续 ToolResult 要合并进同一个 user turn）
//   4. SSE 事件：message_start / content_block_start / content_block_delta / message_delta
public final class AnthropicClient implements ModelClient {

    public static final String DEFAULT_BASE_URL = "https://api.anthropic.com";
    public static final String ANTHROPIC_VERSION = "2023-06-01";
    public static final int DEFAULT_MAX_TOKENS = 8192;

    private static final ObjectMapper JSON = new ObjectMapper();

    private final String apiKey;
    private final String baseUrl;
    private final String model;
    private final int maxTokens;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();

    public AnthropicClient(String apiKey, String baseUrl, String model) {
        this(apiKey, baseUrl, model, DEFAULT_MAX_TOKENS);
    }

    public AnthropicClient(String apiKey, String baseUrl, String model, int maxTokens) {
        this.apiKey = apiKey;
        this.baseUrl = (baseUrl == null || baseUrl.isBlank()) ? DEFAULT_BASE_URL : baseUrl.trim();
        this.model = model;
        this.maxTokens = maxTokens <= 0 ? DEFAULT_MAX_TOKENS : maxTokens;
    }

    @Override
    public Message.Assistant complete(String systemPrompt, List<Message> messages, List<ToolSpec> tools) throws Exception {
        return complete(systemPrompt, messages, tools, chunk -> {
        });
    }

    @Override
    public Message.Assistant complete(String systemPrompt, List<Message> messages, List<ToolSpec> tools,
                                      Consumer<String> onText) throws Exception {
        return complete(systemPrompt, messages, tools, onText, usage -> {
        });
    }

    @Override
    public Message.Assistant complete(String systemPrompt, List<Message> messages, List<ToolSpec> tools,
                                      Consumer<String> onText, Consumer<ModelUsage> onUsage) throws Exception {
        return complete(systemPrompt, messages, tools, onText, onUsage, reasoning -> {
        });
    }

    //-------------------------------------
    @Override
    public Message.Assistant complete(String systemPrompt, List<Message> messages, List<ToolSpec> tools,
                                      Consumer<String> onText, Consumer<ModelUsage> onUsage,
                                      Consumer<String> onReasoning) throws Exception {
        String body = buildRequestBody(systemPrompt, messages, tools, true);
        String endpoint = baseUrl.endsWith("/") ? baseUrl + "v1/messages" : baseUrl + "/v1/messages";
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofMinutes(2))
                .header("Content-Type", "application/json")
                .header("x-api-key", apiKey)
                .header("anthropic-version", ANTHROPIC_VERSION)
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());//服务端返回的响应对象
        if (response.statusCode() >= 400) {
            try (InputStream errStream = response.body()) {
                String error = new String(errStream.readAllBytes(), StandardCharsets.UTF_8);
                throw new RuntimeException("Anthropic API error " + response.statusCode() + ": "
                        + error.substring(0, Math.min(500, error.length())));
            }
        }
        return parseSse(response.body(), onText, onUsage, onReasoning);
    }
    //-------------------------------------

    //-------------------------------------
    // 构造 Anthropic /v1/messages 请求体 JSON（不联网就能测）。
    String buildRequestBody(String systemPrompt, List<Message> messages, List<ToolSpec> tools, boolean stream) throws Exception {
        ObjectNode root = JSON.createObjectNode();
        root.put("model", model);
        root.put("max_tokens", maxTokens);
        root.put("stream", stream);
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            root.put("system", systemPrompt);
        }

        ArrayNode msgs = root.putArray("messages");
        ArrayNode pendingToolResults = null;
        for (Message message : messages) {
            if (message instanceof Message.ToolResult tr) {
                // Anthropic 要求连续的 tool_result 合并在同一个 user turn 的 content 数组里
                if (pendingToolResults == null) {
                    ObjectNode userNode = msgs.addObject();
                    userNode.put("role", "user");
                    pendingToolResults = userNode.putArray("content");
                }
                ObjectNode block = pendingToolResults.addObject();
                block.put("type", "tool_result");
                block.put("tool_use_id", tr.toolCallId());
                block.put("content", tr.content() == null ? "" : tr.content());
                if (tr.isError()) {
                    block.put("is_error", true);
                }
                continue;
            }
            pendingToolResults = null;
            switch (message) {
                case Message.User u -> {
                    ObjectNode m = msgs.addObject();
                    m.put("role", "user");
                    m.put("content", u.content() == null ? "" : u.content());
                }
                case Message.Summary s -> {
                    ObjectNode m = msgs.addObject();
                    m.put("role", "user");
                    m.put("content", "[对话摘要]\n" + (s.text() == null ? "" : s.text()));
                }
                case Message.Assistant a -> {
                    ObjectNode m = msgs.addObject();
                    m.put("role", "assistant");
                    ArrayNode content = m.putArray("content");
                    if (a.content() != null && !a.content().isEmpty()) {
                        ObjectNode textBlock = content.addObject();
                        textBlock.put("type", "text");
                        textBlock.put("text", a.content());
                    }
                    for (ToolCall call : a.toolCalls()) {
                        ObjectNode toolBlock = content.addObject();
                        toolBlock.put("type", "tool_use");
                        toolBlock.put("id", call.id());
                        toolBlock.put("name", call.name());
                        toolBlock.set("input", parseJsonObjectOrEmpty(call.arguments()));
                    }
                }
                case Message.ToolResult ignored -> {
                }
            }
        }

        if (tools != null && !tools.isEmpty()) {
            ArrayNode ts = root.putArray("tools");
            for (ToolSpec tool : tools) {
                ObjectNode t = ts.addObject();
                t.put("name", tool.name());
                t.put("description", tool.description());
                t.set("input_schema", JSON.readTree(tool.parametersSchema()));
            }
        }
        return JSON.writeValueAsString(root);//和 toString()相比  这个方法任何 Java 对象都能稳定转成严格合法的 JSON 字符串
    }
    //把工具参数的字符串 raw 安全地转成一个 JSON 对象 {...}；只要它不是合法的 JSON 对象，就兜底返回一个空对象 {}，不让程序炸掉。
    private static JsonNode parseJsonObjectOrEmpty(String raw) {
        if (raw == null || raw.isBlank()) {
            return JSON.createObjectNode();
        }
        try {
            JsonNode node = JSON.readTree(raw);
            return node.isObject() ? node : JSON.createObjectNode();
        } catch (Exception e) {
            return JSON.createObjectNode();
        }
    }
    //-------------------------------------

    //-------------------------------------
    // 解析 Anthropic 非流式响应 JSON 的 content 数组（text / thinking / tool_use）
    //--------------它负责把 Anthropic（Claude）/v1/messages 返回的一次性（非流式）JSON 响应，翻译成你项目统一的 Message.Assistant(--------
    Message.Assistant parseResponse(String body) throws Exception {
        JsonNode root = JSON.readTree(body);
        StringBuilder text = new StringBuilder();
        StringBuilder reasoning = new StringBuilder();
        List<ToolCall> toolCalls = new ArrayList<>();

        for (JsonNode block : root.path("content")) {
            String type = block.path("type").asText("");
            switch (type) {
                case "text" -> {
                    if (block.path("text").isTextual()) {
                        text.append(block.path("text").asText());
                    }
                }
                case "thinking" -> {
                    if (block.path("thinking").isTextual()) {
                        reasoning.append(block.path("thinking").asText());
                    }
                }
                case "tool_use" -> {
                    String id = block.path("id").asText("");
                    String name = block.path("name").asText("");
                    JsonNode inputNode = block.get("input");
                    String arguments = (inputNode == null || inputNode.isNull())
                            ? "{}"
                            : JSON.writeValueAsString(inputNode);
                    toolCalls.add(new ToolCall(id, name, arguments));
                }
                default -> {
                    // 忽略未知内容块类型，保持向后兼容
                }
            }
        }

        return new Message.Assistant(text.toString(), toolCalls, reasoning.toString());
    }
    //-------------------------------------

    //-------------------------------------
    // 解析 Anthropic SSE 流（message_start / content_block_start / content_block_delta / message_delta / message_stop）
    // 分别回调 onText / onUsage / onReasoning，并把 input_json_delta 碎片拼成完整 ToolCall。
    //上面是非流式的
    Message.Assistant parseSse(InputStream in,
                               Consumer<String> onText,
                               Consumer<ModelUsage> onUsage,
                               Consumer<String> onReasoning) throws Exception {
        Consumer<String> textSink = onText == null ? s -> {
        } : onText;
        Consumer<ModelUsage> usageSink = onUsage == null ? u -> {
        } : onUsage;
        Consumer<String> reasoningSink = onReasoning == null ? s -> {
        } : onReasoning;

        StringBuilder text = new StringBuilder();
        StringBuilder reasoning = new StringBuilder();
        Map<Integer, ToolUseAccumulator> toolBlocks = new TreeMap<>();

        int inputTokens = 0;
        int outputTokens = 0;
        int cacheReadTokens = 0;
        boolean sawUsage = false;//要不要在流结束时回调 onUsage

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                if (!line.startsWith("data:")) {
                    continue;
                }
                String payload = line.substring(5).trim();
                if (payload.isEmpty() || "[DONE]".equals(payload)) {
                    continue;
                }
                JsonNode event = JSON.readTree(payload);
                String type = event.path("type").asText("");
                switch (type) {
                    case "message_start" -> {
                        JsonNode usage = event.path("message").path("usage");
                        if (usage.isObject()) {
                            inputTokens = usage.path("input_tokens").asInt(inputTokens);
                            cacheReadTokens = usage.path("cache_read_input_tokens").asInt(cacheReadTokens);
                            outputTokens = usage.path("output_tokens").asInt(outputTokens);
                            sawUsage = true;
                        }
                    }
                    case "content_block_start" -> {
                        int index = event.path("index").asInt(-1);
                        JsonNode block = event.path("content_block");
                        if (index >= 0 && "tool_use".equals(block.path("type").asText(""))) {
                            ToolUseAccumulator acc = new ToolUseAccumulator(
                                    block.path("id").asText(""),
                                    block.path("name").asText(""));
                            toolBlocks.put(index, acc);
                        }
                    }
                    case "content_block_delta" -> {
                        int index = event.path("index").asInt(-1);
                        JsonNode delta = event.path("delta");
                        String deltaType = delta.path("type").asText("");
                        switch (deltaType) {
                            case "text_delta" -> {
                                String piece = delta.path("text").asText("");
                                if (!piece.isEmpty()) {
                                    text.append(piece);
                                    textSink.accept(piece);
                                }
                            }
                            case "thinking_delta" -> {
                                String piece = delta.path("thinking").asText("");
                                if (!piece.isEmpty()) {
                                    reasoning.append(piece);
                                    reasoningSink.accept(piece);
                                }
                            }
                            case "input_json_delta" -> {
                                ToolUseAccumulator acc = toolBlocks.get(index);
                                if (acc != null) {
                                    acc.appendArguments(delta.path("partial_json").asText(""));
                                }
                            }
                            default -> {
                                // 忽略 signature_delta 等暂不需要的增量类型
                            }
                        }
                    }
                    case "message_delta" -> {
                        JsonNode usage = event.path("usage");
                        if (usage.isObject()) {
                            inputTokens = usage.path("input_tokens").asInt(inputTokens);
                            cacheReadTokens = usage.path("cache_read_input_tokens").asInt(cacheReadTokens);
                            outputTokens = usage.path("output_tokens").asInt(outputTokens);
                            sawUsage = true;
                        }
                    }
                    case "message_stop" -> {
                        // 流正常结束
                        if (sawUsage) {
                            usageSink.accept(new ModelUsage(inputTokens, outputTokens, cacheReadTokens));
                            sawUsage = false;
                        }
                        List<ToolCall> calls = toolBlocks.values().stream()
                                .map(ToolUseAccumulator::finish)
                                .toList();
                        return new Message.Assistant(text.toString(), calls, reasoning.toString());
                    }
                    default -> {
                        // 忽略 ping / content_block_stop 等事件
                    }
                }
            }
        }

        if (sawUsage) {
            usageSink.accept(new ModelUsage(inputTokens, outputTokens, cacheReadTokens));
        }
        List<ToolCall> calls = toolBlocks.values().stream()
                .map(ToolUseAccumulator::finish)
                .toList();
        return new Message.Assistant(text.toString(), calls, reasoning.toString());
    }

    private static final class ToolUseAccumulator {
        private final String id;
        private final String name;
        private final StringBuilder arguments = new StringBuilder();

        ToolUseAccumulator(String id, String name) {
            this.id = id;
            this.name = name;
        }

        void appendArguments(String partialJson) {
            if (partialJson != null) {
                arguments.append(partialJson);
            }
        }

        ToolCall finish() {
            String args = arguments.length() == 0 ? "{}" : arguments.toString();
            return new ToolCall(id, name, args);
        }
    }
    //-------------------------------------
}
