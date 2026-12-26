package agent.core;

import agent.model.ModelClient;

import java.util.List;

// 摘要器：把一段要被裁掉的对话浓缩成结构化摘要。
// 持有 ModelClient——这是整个压缩方案里唯一调模型的地方（花钱、可能失败）。
//
// 输入是投影里 [0, cut) 那段消息。如果之前压缩过，这段的第一条就是旧摘要
// （"[早前对话摘要]"开头的 User）——拆出来放进 <previous-summary>，
// 其余作为新对话，让模型在旧摘要基础上更新，而不是从零重读。
public final class Summarizer {

    // 首次摘要的指令：固定章节结构，让下一个读摘要的模型能快速接续工作
    private static final String SUMMARY_INSTRUCTIONS = """
            把上面的对话压缩成结构化摘要，供另一个 AI 助手接续工作。严格使用以下格式：

            ## 目标
            [用户想完成什么]

            ## 约束与偏好
            - [用户提出的要求，没有则写"（无）"]

            ## 进展
            ### 已完成
            - [做了什么，涉及什么文件]

            ### 进行中
            - [正在做但没完的事]

            ## 关键决定
            - [决定]：[简要原因]

            ## 下一步
            1. [接下来该做什么]

            ## 关键上下文
            - [继续工作必需的具体信息：精确的文件路径、函数名、错误信息]

            每节保持简洁。文件路径、函数名、错误信息必须原样保留，不要改写。直接输出摘要，不要加开场白。""";

    // 增量更新的指令：有旧摘要时用，核心是"保留旧的、补充新的"
    private static final String UPDATE_INSTRUCTIONS = """
            上面的 <previous-summary> 是之前对话的摘要，<conversation> 是那之后新发生的对话。
            请更新旧摘要。规则：
            - 保留旧摘要里的所有仍然有效的信息
            - 加入新对话里的进展、决定和上下文
            - "进展"一节：完成的事项从"进行中"移到"已完成"
            - 根据最新状态更新"下一步"
            - 文件路径、函数名、错误信息必须原样保留
            - 确实过时的内容可以删掉

            输出和旧摘要相同的格式（目标 / 约束与偏好 / 进展 / 关键决定 / 下一步 / 关键上下文）。
            直接输出更新后的摘要，不要加开场白。""";

    private final ModelClient model;

    public Summarizer(ModelClient model) {
        this.model = model;
    }

    // 把一段对话浓缩成摘要正文。失败（异常、空回复）抛异常，由调用方兜底。
    public String summarize(List<Message> messages) throws Exception {
        String previousSummary = null;
        List<Message> newMessages = messages;
        if (!messages.isEmpty()
                && messages.get(0) instanceof Message.User u
                && u.content().startsWith(ContextProjector.SUMMARY_PREFIX)) {
            previousSummary = u.content().substring(ContextProjector.SUMMARY_PREFIX.length());
            newMessages = messages.subList(1, messages.size());
        }

        StringBuilder prompt = new StringBuilder();
        prompt.append("<conversation>\n").append(serialize(newMessages)).append("\n</conversation>\n\n");
        if (previousSummary != null) {
            prompt.append("<previous-summary>\n").append(previousSummary).append("\n</previous-summary>\n\n");
        }
        prompt.append(previousSummary != null ? UPDATE_INSTRUCTIONS : SUMMARY_INSTRUCTIONS);

        Message.Assistant reply = model.complete(
                "你是一个对话摘要助手。",
                List.of(new Message.User(prompt.toString())),
                List.of(),
                chunk -> { });
        SummaryGuard.Verdict verdict = SummaryGuard.checkReply(reply.content(), !reply.toolCalls().isEmpty());
        if (verdict instanceof SummaryGuard.Verdict.Bail b) {
            throw new IllegalStateException(b.reason());
        }
        return reply.content();
    }

    // 把消息列表转成一段可读的文本，塞进 <conversation> 标签里。
    // 不是 JSON——是给模型"阅读"的，所以用自然一点的排版。
    static String serialize(List<Message> messages) {
        StringBuilder sb = new StringBuilder();
        for (Message m : messages) {
            switch (m) {
                case Message.User u ->
                        sb.append("User: ").append(u.content()).append('\n');
                case Message.Assistant a -> {
                    if (!a.content().isEmpty()) {
                        sb.append("Assistant: ").append(a.content()).append('\n');
                    }
                    for (ToolCall call : a.toolCalls()) {
                        sb.append("Assistant 调用工具 ").append(call.name())
                                .append("，参数：").append(call.arguments()).append('\n');
                    }
                }
                case Message.ToolResult t ->
                        sb.append("工具结果: ").append(t.content()).append('\n');
                case Message.Summary s -> {
                    // 投影里没有 Summary，防御性忽略
                }
            }
        }
        return sb.toString();
    }
}
