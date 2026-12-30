package agent.core;

import agent.model.ModelClient;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

// TODO(WF-3): 确定性工作流执行器（参考 wudao engine/src/workflow/runner.ts）。
// 和 AgentLoop 平级并列：步骤由代码固定编排，靠 WorkflowJournal 实现崩溃断点续跑、零重复调模型。
public final class WorkflowRunner {

    public record Step(String prompt, String opts) {
        public Step(String prompt) {
            this(prompt, "{}");
        }
    }

    private final ModelClient model;
    private final WorkflowJournal journal;
    private final Path journalFile;

    public WorkflowRunner(ModelClient model, WorkflowJournal journal, Path journalFile) {
        this.model = model;
        this.journal = journal;
        this.journalFile = journalFile;
    }

    // 执行固定步骤工作流：前缀指纹命中的步骤直接复用缓存，未命中的才调模型并立即落盘。
    public List<String> run(List<Step> steps) throws Exception {
        if (steps == null || steps.isEmpty()) {
            return List.of();
        }
        List<String> expectedKeys = new ArrayList<>(steps.size());
        /** add之后expectedKeys里面的内容
         * [
         *   "9f2a1c8b03e4d71122aa33bb",   // step 0 的指纹
         *   "4d7e8a1122cc33dd44ee55ff",   // step 1 的指纹
         *   "c0ffee1234567890abcdef01"    // step 2 的指纹
         * ]
         */
        for (Step step : steps) {
            expectedKeys.add(WorkflowJournal.contentKey(step.prompt(), step.opts()));
        }
        List<WorkflowJournal.Entry> reusable = journal.truncateOnMismatch(expectedKeys);
        // 用合法前缀重置内存日志，避免旧版本同 seq 记录残留
        journal.replaceEntries(reusable);

        List<String> outputs = new ArrayList<>(steps.size());
        for (int i = 0; i < steps.size(); i++) {
            if (i < reusable.size()) {
                outputs.add(reusable.get(i).output());
                continue;
            }
            Step step = steps.get(i);
            Message.Assistant reply = model.complete(
                    "你是一个工作流步骤助手。",
                    List.of(new Message.User(step.prompt())),
                    List.of());
            String out = reply.content() == null ? "" : reply.content();
            journal.append(i, expectedKeys.get(i), out);
            if (journalFile != null) {
                journal.save(journalFile);
            }
            outputs.add(out);
        }
        return outputs;
    }

    // 便捷方法：直接从磁盘加载/新建 journal
    public static WorkflowRunner fromFile(ModelClient model, Path journalFile) throws IOException {
        return new WorkflowRunner(model, WorkflowJournal.load(journalFile), journalFile);
    }
}
