package agent.store;

import agent.core.Message;
import agent.core.ToolCall;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SessionStoreTest {

    @TempDir
    Path workspace;

    private Path sessionFile() {
        return workspace.resolve("sessions").resolve("test.jsonl");
    }

    // 测什么：append 一条 user 消息，文件里出现一行对应 JSON
    @Test
    void appendWritesOneJsonLine() throws Exception {
        SessionStore store = new SessionStore(sessionFile());
        store.append(new Message.User("hello"));
        List<String> lines = Files.readAllLines(sessionFile());
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).contains("\"type\":\"user\""));
        assertTrue(lines.get(0).contains("hello"));
    }

    // 测什么：append 再 load，消息原样回来（往返无损）
    @Test
    void roundTripPreservesMessages() throws Exception {
        SessionStore store = new SessionStore(sessionFile());
        store.append(new Message.User("hi"));
        store.append(new Message.Assistant("answer", List.of()));
        store.append(new Message.Assistant("", List.of(new ToolCall("c1", "read_file", "{\"path\":\"a.txt\"}"))));
        store.append(new Message.ToolResult("c1", "file content"));
        List<Message> messages = store.load();
        assertEquals(4, messages.size());
        Message.Assistant assistant = assertInstanceOf(Message.Assistant.class, messages.get(2));
        assertEquals(1, assistant.toolCalls().size());
        assertEquals("read_file", assistant.toolCalls().get(0).name());
        assertEquals("{\"path\":\"a.txt\"}", assistant.toolCalls().get(0).arguments());
    }

    // 测什么：文件不存在时 load 返回空列表而不是抛异常
    @Test
    void loadMissingFileReturnsEmpty() {
        SessionStore store = new SessionStore(sessionFile());
        assertTrue(store.load().isEmpty());
    }

    // 测什么：最后一行是写了一半的坏 JSON（模拟断电），load 跳过它但保住前面的好行
    @Test
    void corruptTailLineIsSkipped() throws Exception {
        SessionStore store = new SessionStore(sessionFile());
        store.append(new Message.User("good"));

        // 手动往文件尾追加半个 JSON——模拟 append 到一半断电
        Files.writeString(sessionFile(), "{\"type\":\"user\",\"content\":\"corrupt",
                java.nio.file.StandardOpenOption.APPEND);

        List<Message> messages = store.load();
        assertEquals(1, messages.size());
        Message.User user = assertInstanceOf(Message.User.class, messages.get(0));
        assertEquals("good", user.content());
    }

    // 测什么：type 字段不认识的行被跳过
    @Test
    void unknownTypeIsSkipped() throws Exception {
        Files.createDirectories(sessionFile().getParent());
        Files.writeString(sessionFile(),
                "{\"type\":\"user\",\"content\":\"ok\"}\n{\"type\":\"alien\",\"x\":1}\n");
        SessionStore store = new SessionStore(sessionFile());

        List<Message> messages = store.load();
        assertEquals(1, messages.size());
        assertInstanceOf(Message.User.class, messages.get(0));
    }

    // 测什么：压缩记录 append 再 load，text 和 keepLast 都原样回来（往返无损）。
    //         这是整个方案的地基——摘要丢了，resume 后就得重新花钱摘要。
    @Test
    void summaryRoundTrip() throws Exception {
        SessionStore store = new SessionStore(sessionFile());

        // 真实摘要是多行的、带引号和反斜杠——故意用这种文本，验证 JSON 转义没把一行拆成多行
        String text = "## Goal\n用户要做一个 Java agent，\"压缩阶梯\"已完成\n路径 C:\\work\\a.txt";
        store.append(new Message.Summary(text, 8));

        List<Message> messages = store.load();

        assertEquals(1, messages.size());
        Message.Summary summary = assertInstanceOf(Message.Summary.class, messages.get(0));
        assertEquals(text, summary.text());
        assertEquals(8, summary.keepLast());
        assertEquals(1, Files.readAllLines(sessionFile()).size());   // 多行文本仍然只占文件里的一行
    }
}
