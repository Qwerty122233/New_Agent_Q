package agent.model;

import agent.core.Message;
import agent.core.ModelUsage;
import agent.core.ToolCall;
import agent.core.ToolSpec;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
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

// 流式版本（SSE）：服务器一边生成一边按行吐 data: {...} 块，我们逐行解析。
// 文本块通过 onText 回调实时交给上层（Main 里就是逐字打印）；tool_call 碎片攒起来最后拼完整。
public final class DeepSeekClient implements ModelClient {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_ATTEMPTS = 4;   // 最多试 4 次（1 次原始 + 3 次重试）

    private final String apiKey;
    private final String baseUrl; //https://api.deepseek.com
    private final String model;  //例如 deepseek-chat
    private final long backoffBaseMs;   // 退避基数：第 n 次重试前等 backoffBaseMs << (n-1) 毫秒
    private final ModelFallback.ReasoningReplayPolicy replayPolicy;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();

    public DeepSeekClient(String apiKey, String baseUrl, String model) {
        this(apiKey, baseUrl, model, 1000, ModelFallback.ReasoningReplayPolicy.NEVER);
    }

    public DeepSeekClient(String apiKey, String baseUrl, String model,
                          ModelFallback.ReasoningReplayPolicy replayPolicy) {
        this(apiKey, baseUrl, model, 1000, replayPolicy);
    }

    // 包私有构造器：测试传几毫秒的基数，免得重试测试真的等上好几秒
    DeepSeekClient(String apiKey, String baseUrl, String model, long backoffBaseMs) {
        this(apiKey, baseUrl, model, backoffBaseMs, ModelFallback.ReasoningReplayPolicy.NEVER);
    }

    DeepSeekClient(String apiKey, String baseUrl, String model, long backoffBaseMs,
                   ModelFallback.ReasoningReplayPolicy replayPolicy) {
        this.apiKey = apiKey;
        this.baseUrl = baseUrl;
        this.model = model;
        this.backoffBaseMs = backoffBaseMs;
        this.replayPolicy = replayPolicy == null ? ModelFallback.ReasoningReplayPolicy.NEVER : replayPolicy;
    }

    // 旧签名保留：不想要实时回调的调用方（AgentLoop、老测试）传个空回调即可

    /**
     * 这段主要是获取content、OnText、PendingCall
     * context 模型整理的整段文字回答的存档
     * onText  每来一小段文字就当场通知（调用回调函数)
     * pendingCalls 工具调用的碎片收集器列表
     * @param systemPrompt agent传过来的字符串
     * @param messages 对话的完整历史
     * @param tools  工具列表
     * @return
     * @throws Exception
     */
    @Override
    public Message.Assistant complete(String systemPrompt, List<Message> messages, List<ToolSpec> tools) throws Exception {
        return complete(systemPrompt, messages, tools, chunk -> {
        });
    }

    // SSE 版本：模型每吐一个文本块就调一次 onText。
    // 这一层带重试：429/5xx/网络错误按指数退避重试，硬错误（4xx 其他）立刻抛。
    @Override
    public Message.Assistant complete(String systemPrompt, List<Message> messages, List<ToolSpec> tools,
                                      java.util.function.Consumer<String> onText) throws Exception {
        return complete(systemPrompt, messages, tools, onText, usage -> {
        });
    }

    @Override
    public Message.Assistant complete(String systemPrompt, List<Message> messages, List<ToolSpec> tools,
                                      java.util.function.Consumer<String> onText,
                                      java.util.function.Consumer<ModelUsage> onUsage) throws Exception {
        return complete(systemPrompt, messages, tools, onText, onUsage, r -> {
        });
    }

    @Override
    public Message.Assistant complete(String systemPrompt, List<Message> messages, List<ToolSpec> tools,
                                      java.util.function.Consumer<String> onText,
                                      java.util.function.Consumer<ModelUsage> onUsage,
                                      java.util.function.Consumer<String> onReasoning) throws Exception {
        java.util.function.Consumer<ModelUsage> usageSink = onUsage == null ? u -> {
        } : onUsage;
        java.util.function.Consumer<String> reasoningSink = onReasoning == null ? r -> {
        } : onReasoning;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                return completeOnce(systemPrompt, messages, tools, onText, usageSink, reasoningSink);
            } catch (ApiException e) {
                if (!e.retryable() || attempt == MAX_ATTEMPTS) {
                    throw e;
                }
            } catch (java.io.IOException e) {
                if (attempt == MAX_ATTEMPTS) {
                    throw e;
                }
            }
            Thread.sleep(backoffBaseMs << (attempt - 1));
        }
        throw new IllegalStateException("unreachable");
    }

    // 单次尝试：发一次请求、读一次流。失败抛异常，由上面的重试层决定要不要再来。
    private Message.Assistant completeOnce(String systemPrompt, List<Message> messages, List<ToolSpec> tools,
                                           java.util.function.Consumer<String> onText,
                                           java.util.function.Consumer<ModelUsage> onUsage,
                                           java.util.function.Consumer<String> onReasoning) throws Exception {
        String body = buildRequestBody(systemPrompt, messages, tools, true);
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
                .timeout(Duration.ofMinutes(2))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() >= 400) {
            String error = new String(response.body().readAllBytes());
            throw new ApiException(response.statusCode(),
                    error.substring(0, Math.min(500, error.length())));
        }
//-------------这段代码负责把大模型返回的 SSE 流式碎片“一边实时推出去显示，一边在本地重新拼成一条完整的 Message.Assistant”------------------------------
        StringBuilder content = new StringBuilder();//模型正式回复的正文
        StringBuilder reasoningBuffer = new StringBuilder();//推理模型的思考过程
        List<ToolCallAccumulator> pendingCalls = new ArrayList<>(); //模型发起的工具调用

        try (BufferedReader in = new BufferedReader(new InputStreamReader(response.body(), java.nio.charset.StandardCharsets.UTF_8))) {
            for (String line = in.readLine(); line != null; line = in.readLine()) {
                if (!line.startsWith("data:")) {
                    continue;
                }
                String payload = line.substring(5).trim();
                if (payload.equals("[DONE]")) {
                    break;
                }
                JsonNode chunk = JSON.readTree(payload);
                JsonNode usageNode = chunk.path("usage");
                if (usageNode.isObject()) {
                    onUsage.accept(parseUsage(usageNode));//AgentLoop层接住了他？
                }
                JsonNode delta = chunk.path("choices").path(0).path("delta");//增量内容

                String reasoning = extractReasoning(delta);//推理模型才有的  思考过程碎片
                if (!reasoning.isEmpty()) {
                    reasoningBuffer.append(reasoning);
                    onReasoning.accept(reasoning);
                }

                if (delta.path("content").isTextual()) {
                    String piece = delta.path("content").asText();
                    content.append(piece);
                    onText.accept(piece);
                }

                for (JsonNode call : delta.path("tool_calls")) {
                    int index = call.path("index").asInt();
                    while (pendingCalls.size() <= index) {
                        pendingCalls.add(new ToolCallAccumulator());
                    }
                    pendingCalls.get(index).absorb(call);
                }
            }
        }
        List<ToolCall> calls = pendingCalls.stream().map(ToolCallAccumulator::finish).toList();//每个元素调用 .finish() 后，变成 ToolCall.java
        return new Message.Assistant(
                content.length() == 0 ? null : content.toString(),
                calls,
                reasoningBuffer.toString());
    }
//-----------------------------------------------------------------------------------------
    // API 返回的 HTTP 错误，带状态码——重试层靠它判断"要不要再来一次"
    private static final class ApiException extends RuntimeException {
        final int statusCode;
        ApiException(int statusCode, String body) {
            super("API error " + statusCode + ": " + body);
            this.statusCode = statusCode;
        }
        boolean retryable() {
            return statusCode == 429 || statusCode >= 500;
        }
    }

    // 攒一个 tool_call 的碎片：id/name 通常只来一次，arguments 是多次到来的字符串片段
    private static final class ToolCallAccumulator {
        String id;
        String name;
        final StringBuilder arguments = new StringBuilder();

        void absorb(JsonNode call) {
            if (call.path("id").isTextual()) {
                id = call.path("id").asText();
            }
            JsonNode fn = call.path("function");
            if (fn.path("name").isTextual()) {
                name = fn.path("name").asText();
            }
            if (fn.path("arguments").isTextual()) {
                arguments.append(fn.path("arguments").asText());
            }
        }

        ToolCall finish() {
            return new ToolCall(id, name, arguments.toString());
        }
    }

    // 提取推理模型 SSE delta 里的 reasoning_content 片段；没有则返回空串。
    static String extractReasoning(JsonNode delta) {
        return delta.path("reasoning_content").isTextual()
                ? delta.path("reasoning_content").asText()
                : "";
    }

    // 解析 usage JSON 块：优先读 DeepSeek 的 prompt_cache_hit_tokens，没有则回落 OpenAI 的 prompt_tokens_details.cached_tokens
    static ModelUsage parseUsage(JsonNode usageNode) {
        int prompt = usageNode.path("prompt_tokens").asInt(0);
        int completion = usageNode.path("completion_tokens").asInt(0);
        int cacheHit = usageNode.has("prompt_cache_hit_tokens")
                ? usageNode.path("prompt_cache_hit_tokens").asInt(0)
                : usageNode.path("prompt_tokens_details").path("cached_tokens").asInt(0);
        return new ModelUsage(prompt, completion, cacheHit);
    }

    // 包私有方法，不联网也能测：把消息列表和工具列表拼成 API 要的 JSON 字符串
    String buildRequestBody(String systemPrompt, List<Message> messages, List<ToolSpec> tools) throws Exception {
        return buildRequestBody(systemPrompt, messages, tools, false);
    }
    // stream=true 时响应变成 SSE 行流；false 是老的一次性 JSON（留给测试和非流式场景）
    //最后一个参数是流氏输出
    String buildRequestBody(String systemPrompt, List<Message> messages, List<ToolSpec> tools, boolean stream) throws Exception {
        ObjectNode root = JSON.createObjectNode();
        root.put("model", model);
        if (stream) {
            root.put("stream", true);
            // 流式模式下必须显式要求返回 usage，否则服务器不会在末尾附带 token 与 cache 命中账单
            root.putObject("stream_options").put("include_usage", true);
        }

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
                    // 默认 NEVER 不回放，保证前缀字节稳定并避免推理链撑爆上下文
                    if (shouldReplayReasoning(a)) {
                        m.put("reasoning_content", a.reasoningContent());
                    }
                    //把 Message.Assistant 里的工具调用列表，序列化成 OpenAI/DeepSeek API 要求的 tool_calls JSON 格式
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
                case Message.Summary s -> {
                    // 压缩记录不该原样出现在 API 请求里——投影时它会被换成 User 消息。
                    // 走到这说明 AgentLoop 的投影逻辑漏了它，是程序错误，直接炸出来好查。
                    throw new IllegalStateException("raw Summary record must not reach the API");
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

    //决定在下一轮发请求时，要不要把上一轮推理模型（assistant）的思考过程 reasoning_content 一并塞回历史消息里传给模型
    private boolean shouldReplayReasoning(Message.Assistant a) {
        if (a.reasoningContent() == null || a.reasoningContent().isEmpty()) {
            return false;
        }
        return switch (replayPolicy) {
            case NEVER -> false;
            case TOOL_CALL_TURNS -> !a.toolCalls().isEmpty();
            case ALWAYS -> true;
        };
    }
    /**
     * 先看系统环境变量"AGENT_API_KEY" 没有再读当前目录的.env文件，都没有就抛异常。这样密钥不会出现在代码
     * 也不会被提交到git中
     * @return
     */
    public static DeepSeekClient fromEnv() {
        return fromEnv("deepseek-chat", ModelFallback.ReasoningReplayPolicy.NEVER);
    }

    public static DeepSeekClient fromEnv(String modelName) {
        return fromEnv(modelName, ModelFallback.ReasoningReplayPolicy.NEVER);
    }

    public static DeepSeekClient fromEnv(String modelName, ModelFallback.ReasoningReplayPolicy replayPolicy) {
        String key = readSetting("AGENT_API_KEY");
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("AGENT_API_KEY not set");
        }
        return new DeepSeekClient(key, "https://api.deepseek.com", modelName, replayPolicy);
    }

    // 优先读系统环境变量，没有再读当前目录的 .env 文件
    public static String readSetting(String name) {
        String value = System.getenv(name);
        if (value != null && !value.isBlank()) {
            return value;
        }
        Path envFile = Path.of(".env");
        if (Files.isRegularFile(envFile)) {
            try {
                String prefix = name + "=";
                for (String line : Files.readAllLines(envFile)) {
                    if (line.startsWith(prefix)) {
                        return line.substring(prefix.length()).trim();
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }
}
