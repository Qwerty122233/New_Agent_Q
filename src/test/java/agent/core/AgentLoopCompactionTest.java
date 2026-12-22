package agent.core;

import agent.model.ModelClient;
import agent.model.ScriptedModel;
import agent.store.SessionStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

// 事件式压缩接进 AgentLoop 的测试。
// 用极小的窗口配置触发压缩：contextWindow / reserveTokens / keepRecentTokens 都是几十的量级。
class AgentLoopCompactionTest {

    private static Message.User user(String text) {
        return new Message.User(text);
    }

    private static Message.Assistant say(String text) {
        return new Message.Assistant(text, List.of());
    }

    // 造一个 loop：主模型按剧本回复，摘要器用同一个或另一个 ScriptedModel。
    // 压缩配置故意给很小，方便用短消息触发。
    private static AgentLoop loopWithCompaction(ModelClient model, ModelClient summarizerModel,
                                                int contextWindow, int reserveTokens, int keepRecentTokens) {
        return new AgentLoop(model, "system", List.of(), 10,
                (tool, call) -> true, chunk -> { }, null,
                new Summarizer(summarizerModel), contextWindow, reserveTokens, keepRecentTokens);
    }

    // 测什么：投影超阈值 → 账本里追加一条 Summary，且模型收到的投影以摘要消息开头
    @Test
    void overThresholdAppendsSummary() throws Exception {
        ScriptedModel mainModel = new ScriptedModel(List.of(say("答1")));
        ScriptedModel summarizerModel = new ScriptedModel(List.of(say("## 目标\n测试摘要")));
        AgentLoop loop = loopWithCompaction(mainModel, summarizerModel, 50, 10, 10);

        // 每条 40 字符 = 10 token，4 条共 40；加上 run 传的新问题（1 token）→ 41 > 触发线 40
        loop.restore(List.of(
                user("x".repeat(40)), say("y".repeat(40)),
                user("z".repeat(40)), say("w".repeat(40))));

        String answer = loop.run("新的问题");

        assertEquals("答1", answer);
        Message.Summary summary = loop.messages().stream()
                .filter(m -> m instanceof Message.Summary)
                .map(m -> (Message.Summary) m)
                .findFirst()
                .orElseThrow(() -> new AssertionError("ledger has no Summary"));
        assertEquals("## 目标\n测试摘要", summary.text());
        List<Message> lastCall = mainModel.received().get(mainModel.received().size() - 1);
        assertTrue(((Message.User) lastCall.get(0)).content().startsWith("[早前对话摘要]"));
    }

    // 测什么：没超阈值 → 不压缩，账本里没有 Summary
    @Test
    void underThresholdDoesNotCompact() throws Exception {
        ScriptedModel mainModel = new ScriptedModel(List.of(say("答1")));
        ScriptedModel summarizerModel = new ScriptedModel(List.of(say("摘要")));
        AgentLoop loop = loopWithCompaction(mainModel, summarizerModel, 50, 10, 10);

        // 全是短消息：几条加起来不到 10 token，远低于触发线 40
        loop.restore(List.of(user("你好"), say("你好")));

        String answer = loop.run("今天怎么样");

        assertEquals("答1", answer);
        assertTrue(loop.messages().stream().noneMatch(m -> m instanceof Message.Summary));
        assertEquals(0, summarizerModel.calls());
    }

    // 测什么：摘要模型抛异常 → 账本没有 Summary，主流程不崩，正常返回回答
    @Test
    void summarizerFailureAbandonsCompaction() throws Exception {
        ScriptedModel mainModel = new ScriptedModel(List.of(say("答1")));
        // 剧本为空：一调 complete 就抛 "script exhausted"，模拟摘要失败
        ScriptedModel brokenSummarizer = new ScriptedModel(List.of());
        AgentLoop loop = loopWithCompaction(mainModel, brokenSummarizer, 50, 10, 10);

        // 和 TODO 4 同样的超线数据：压缩一定会触发
        loop.restore(List.of(
                user("x".repeat(40)), say("y".repeat(40)),
                user("z".repeat(40)), say("w".repeat(40))));

        String answer = loop.run("新的问题");

        assertEquals("答1", answer);
        assertTrue(loop.messages().stream().noneMatch(m -> m instanceof Message.Summary));
        // 放弃压缩 → 模型看到的是没压缩的投影：第一条就是账本第一条原文
        List<Message> lastCall = mainModel.received().get(mainModel.received().size() - 1);
        assertEquals("x".repeat(40), ((Message.User) lastCall.get(0)).content());
    }

    // 测什么：二次压缩时 keepLast 的换算——账本保留段夹着旧 Summary 时不能漏消息
    @Test
    void secondCompactionCountsLedgerCorrectly() throws Exception {
        ScriptedModel mainModel = new ScriptedModel(List.of(say("答1")));
        ScriptedModel summarizerModel = new ScriptedModel(List.of(say("新摘要")));
        AgentLoop loop = loopWithCompaction(mainModel, summarizerModel, 50, 10, 31);

        // 账本布局（每条 40 字符 = 10 token）：
        //   [0]a [1]b | [2]c [3]d | [4]Summary(旧,keepLast=2) | [5]e [6]f | [7]run传入的新问题
        // 投影 = [摘要User(3tok), c, d, e, f, 新问题(1tok)] 共 44 token > 触发线 40 → 压缩
        // 预算 31：倒攒 1+10+10+10=31 停在投影[2]（d，Assistant）→ 对齐回投影[1]（c）→ cut=1
        // 保留段 = 投影[1,6) = c,d,e,f,新问题 共 5 条，但账本里这段夹着旧 Summary（占位）
        // → 正确 keepLast = 6（多数一步），写错成 5 会丢 c
        loop.restore(List.of(
                user("a".repeat(40)), say("b".repeat(40)),
                user("c".repeat(40)), say("d".repeat(40)),
                new Message.Summary("旧摘要", 2),
                user("e".repeat(40)), say("f".repeat(40))));

        loop.run("新的问题");

        // 账本里现在有两条 Summary：旧的 + 刚追加的
        Message.Summary newSummary = loop.messages().stream()
                .filter(m -> m instanceof Message.Summary)
                .map(m -> (Message.Summary) m)
                .filter(s -> s.text().equals("新摘要"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no new Summary"));
        assertEquals(6, newSummary.keepLast());

        // 行为验证：重新投影后，保留段最早的 c 还在（换算错成 5 它就会丢）
        List<Message> projection = ContextProjector.project(loop.messages());
        assertTrue(projection.stream().anyMatch(
                m -> m instanceof Message.User u && u.content().equals("c".repeat(40))));
    }

    // 测什么：压缩事件持久化后，模拟重启——加载的账本认得 Summary，
    //         不重复摘要，模型直接看到压缩后的投影
    @Test
    void resumeDoesNotResummarize(@TempDir Path tempDir) throws Exception {
        // ---------- 进程 1：触发压缩，落盘 ----------
        ScriptedModel mainModel1 = new ScriptedModel(List.of(say("答1")));
        ScriptedModel summarizerModel1 = new ScriptedModel(List.of(say("## 目标\n测试摘要")));
        AgentLoop loop1 = loopWithCompaction(mainModel1, summarizerModel1, 50, 10, 10);
        loop1.restore(List.of(
                user("x".repeat(40)), say("y".repeat(40)),
                user("z".repeat(40)), say("w".repeat(40))));
        loop1.run("新的问题");
        assertEquals(1, summarizerModel1.calls());

        Path sessionFile = tempDir.resolve("session.jsonl");
        SessionStore store1 = new SessionStore(sessionFile);
        for (Message m : loop1.messages()) {
            store1.append(m);
        }

        // ---------- 进程 2：模拟重启，加载，继续聊 ----------
        List<Message> history = new SessionStore(sessionFile).load();
        assertTrue(history.stream().anyMatch(m -> m instanceof Message.Summary));

        ScriptedModel mainModel2 = new ScriptedModel(List.of(say("答2")));
        ScriptedModel summarizerModel2 = new ScriptedModel(List.of(say("二次摘要")));
        AgentLoop loop2 = loopWithCompaction(mainModel2, summarizerModel2, 50, 10, 10);
        loop2.restore(history);
        String answer = loop2.run("再聊一句");

        assertEquals("答2", answer);
        assertEquals(0, summarizerModel2.calls());
        List<Message> lastCall = mainModel2.received().get(mainModel2.received().size() - 1);
        assertTrue(((Message.User) lastCall.get(0)).content().startsWith("[早前对话摘要]"));
    }
}
