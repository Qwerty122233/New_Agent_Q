package agent.core;

import agent.model.ScriptedModel;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SummarizerTest {

    private static Message.User user(String text) {
        return new Message.User(text);
    }

    private static Message.Assistant say(String text) {
        return new Message.Assistant(text, List.of());
    }

    // 测什么：一段对话 → 浓缩成摘要文本返回（首次摘要）
    @Test
    void firstSummaryReturnsText() throws Exception {
        ScriptedModel model = new ScriptedModel(List.of(say("## 目标\n修 bug")));
        Summarizer summarizer = new Summarizer(model);

        List<Message> conversation = List.of(
                user("帮我修个 bug"),
                say("好的，我看看"),
                user("修好了吗"),
                say("修好了"));

        String summary = summarizer.summarize(conversation);

        assertEquals("## 目标\n修 bug", summary);
        assertEquals(1, model.calls());
    }

    // 测什么：首次摘要的 prompt 里不能有 <previous-summary>
    @Test
    void firstPromptHasNoPreviousSummary() throws Exception {
        ScriptedModel model = new ScriptedModel(List.of(say("摘要")));
        Summarizer summarizer = new Summarizer(model);

        summarizer.summarize(List.of(
                user("帮我修个 bug"),
                say("好的，我看看")));

        List<Message> sent = model.received().get(0);
        assertEquals(1, sent.size());
        String prompt = ((Message.User) sent.get(0)).content();

        assertTrue(prompt.contains("<conversation>"));
        assertTrue(prompt.contains("User: 帮我修个 bug"));
        assertTrue(prompt.contains("Assistant: 好的，我看看"));
        assertFalse(prompt.contains("<previous-summary>"));
    }

    // 测什么：带旧摘要的输入 → prompt 里同时有 <previous-summary> 和 <conversation>，
    //         旧摘要的正文出现在 previous-summary 里，且不再出现在 conversation 里
    @Test
    void updatePromptCarriesPreviousSummary() throws Exception {
        ScriptedModel model = new ScriptedModel(List.of(say("新摘要")));
        Summarizer summarizer = new Summarizer(model);

        summarizer.summarize(List.of(
                user(ContextProjector.SUMMARY_PREFIX + "旧摘要正文"),
                user("把 Jackson 升到 2.18"),
                say("改好了")));

        String prompt = ((Message.User) model.received().get(0).get(0)).content();

        assertTrue(prompt.contains("<previous-summary>\n旧摘要正文\n</previous-summary>"));
        assertTrue(prompt.contains("<conversation>"));
        assertTrue(prompt.contains("User: 把 Jackson 升到 2.18"));
        assertEquals(1, prompt.split("旧摘要正文", -1).length - 1);
        assertFalse(prompt.contains("早前对话摘要"));
        assertTrue(prompt.contains("<previous-summary>") && prompt.indexOf("<previous-summary>") > prompt.indexOf("</conversation>"));
    }

    // 测什么：serialize 的格式——四类消息各占一行，tool 调用带名字和参数
    @Test
    void serializeFormatsAllRoles() {
        List<Message> messages = List.of(
                user("读一下 pom.xml"),
                new Message.Assistant("好的", List.of(
                        new ToolCall("c1", "read_file", "{\"path\":\"pom.xml\"}"),
                        new ToolCall("c2", "grep", "{\"pattern\":\"jackson\"}"))),
                new Message.ToolResult("c1", "<project>...</project>"));

        String text = Summarizer.serialize(messages);

        assertTrue(text.contains("User: 读一下 pom.xml\n"));
        assertTrue(text.contains("Assistant: 好的\n"));
        assertTrue(text.contains("Assistant 调用工具 read_file，参数：{\"path\":\"pom.xml\"}\n"));
        assertTrue(text.contains("Assistant 调用工具 grep，参数：{\"pattern\":\"jackson\"}\n"));
        assertTrue(text.contains("工具结果: <project>...</project>\n"));
    }

    // 测什么：模型回空内容 → 抛异常（调用方兜底用）
    @Test
    void emptySummaryThrows() {
        List<Message> conversation = List.of(user("帮我修个 bug"));

        // content 是空串
        Summarizer empty = new Summarizer(new ScriptedModel(List.of(say(""))));
        assertThrows(IllegalStateException.class, () -> empty.summarize(conversation));

        // content 只有空白
        Summarizer blank = new Summarizer(new ScriptedModel(List.of(say("   \n  "))));
        assertThrows(IllegalStateException.class, () -> blank.summarize(conversation));
    }
}
