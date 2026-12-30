package agent.store;

import agent.core.Message;
import agent.core.SessionTree;
import agent.core.ToolCall;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

// 会话持久化：每条消息追加一行 JSON（JSONL 格式）到文件。
// 一行一条、只增不改——崩溃也最多损失最后半行，不会毁掉整个会话。
public final class SessionStore {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path file;
    public SessionStore(Path file) {
        this.file = file;
    }

    // 把一条信息序列化成一条JSON，追加到会话文件末尾，操作系统写这点东西是毫秒级的
    public void append(Message message) throws IOException {
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Files.writeString(file, toLine(message) + "\n",
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    // 读回全部消息。某一行解析失败就跳过（容忍崩溃时写了一半的坏行），
    // 但不能让一行坏数据毁掉整个会话。
    public List<Message> load() {
        List<Message> messages = new ArrayList<>();
        if (!Files.isRegularFile(file)) {
            return messages;
        }
        try {
            for (String line : Files.readAllLines(file)) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    messages.add(fromLine(line));
                } catch (Exception ignored) {
                }
            }
        } catch (IOException e) {
            return messages;
        }
        return messages;
    }

    // 把一条带树节点元数据（uuid / parentUuid）的消息追加到会话文件末尾。
    public void appendNode(SessionTree.Node node) throws IOException {
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Files.writeString(file, toLine(node) + "\n",
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    // 读回全部树节点。旧格式行没有 uuid / parentUuid 时对应字段为 null，完全向后兼容。
    //  里面 节点格式是SessionTree.Node(uuid, parentUuid, message)
    public List<SessionTree.Node> loadNodes() {
        List<SessionTree.Node> nodes = new ArrayList<>();
        //如果 file 不存在，或者它不是一个普通文件（比如是个文件夹），就直接结束当前方法
        if (!Files.isRegularFile(file)) {
            return nodes;
        }
        try {
            for (String line : Files.readAllLines(file)) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    nodes.add(nodeFromLine(line));
                } catch (Exception ignored) {
                }
            }
        } catch (IOException e) {
            return nodes;
        }
        return nodes;
    }

    // ========== 序列化：Message → 一行 JSON ==========

    String toLine(SessionTree.Node node) {
        ObjectNode json = toJsonNode(node.message());
        if (node.uuid() != null && !node.uuid().isBlank()) {
            json.put("uuid", node.uuid());
        }
        if (node.parentUuid() != null && !node.parentUuid().isBlank()) {
            json.put("parentUuid", node.parentUuid());
        }
        return json.toString();
    }

    // 包私有，方便测试。三种消息各一种格式：
    //   user        {"type":"user","content":"..."}
    //   assistant   {"type":"assistant","content":"...","toolCalls":[{"id","name","arguments"}]}
    //   tool_result {"type":"tool_result","toolCallId":"...","content":"..."}
    //进的是Java对象   出的是Json字符串
    String toLine(Message message) {
        return toJsonNode(message).toString();
    }

    private ObjectNode toJsonNode(Message message) {
        ObjectNode node = JSON.createObjectNode();
        switch (message) {
            case Message.User u -> {
                node.put("type", "user");
                node.put("content", u.content());
            }
            case Message.Assistant a -> {
                node.put("type", "assistant");
                if (a.content() != null) {
                    node.put("content", a.content());
                }
                if (!a.toolCalls().isEmpty()) {
                    ArrayNode calls = node.putArray("toolCalls");
                    for (ToolCall call : a.toolCalls()) {
                        ObjectNode c = calls.addObject();
                        c.put("id", call.id());
                        c.put("name", call.name());
                        c.put("arguments", call.arguments());
                    }
                }
            }
            case Message.ToolResult t -> {
                node.put("type", "tool_result");
                node.put("toolCallId", t.toolCallId());
                node.put("content", t.content());
                // additive-only：只有失败时才落盘 isError，保持成功记录与旧格式字节一致
                if (t.isError()) {
                    node.put("isError", true);
                }
            }
            case Message.Summary s -> {
                node.put("type", "summary");
                node.put("text", s.text());
                node.put("keepLast", s.keepLast());
            }
        }
        return node;
    }

    // ========== 反序列化：一行 JSON → Message ==========

    SessionTree.Node nodeFromLine(String line) throws Exception {
        JsonNode node = JSON.readTree(line);
        String uuid = node.path("uuid").isTextual() ? node.path("uuid").asText() : null;
        String parentUuid = node.path("parentUuid").isTextual() ? node.path("parentUuid").asText() : null;
        Message message = fromLine(line);
        return new SessionTree.Node(uuid, parentUuid, message);
    }
    //将String转化为  Message里面类的类型
    Message fromLine(String line) throws Exception {
        JsonNode node = JSON.readTree(line);
        String type = node.path("type").asText("");
        switch (type) {
            case "user":
                return new Message.User(node.path("content").asText());
            case "assistant": {
                String content = node.path("content").isTextual() ? node.path("content").asText() : null;
                List<ToolCall> calls = new ArrayList<>();
                for (JsonNode c : node.path("toolCalls")) {
                    calls.add(new ToolCall(
                            c.path("id").asText(),
                            c.path("name").asText(),
                            c.path("arguments").asText()));
                }
                return new Message.Assistant(content, calls);
            }
            case "tool_result":
                return new Message.ToolResult(
                        node.path("toolCallId").asText(),
                        node.path("content").asText(),
                        node.path("isError").asBoolean(false));
            case "summary":
                return new Message.Summary(
                        node.path("text").asText(),
                        node.path("keepLast").asInt());
            default:
                throw new IllegalArgumentException("unknown message type: " + type);
        }
    }
}
