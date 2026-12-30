package agent.core;

import agent.model.ModelClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

// WorkflowRunner 端到端测试：验证崩溃续跑零重复调模型 & 修改步骤后只重跑改动点及之后。
class WorkflowRunnerTest {

    @Test
    void resumesFromCrashWithoutRepeatingCompletedSteps(@TempDir Path dir) throws Exception {
        Path journalFile = dir.resolve("workflow.jsonl");
        List<WorkflowRunner.Step> steps = List.of(
                new WorkflowRunner.Step("step 0"),
                new WorkflowRunner.Step("step 1"),
                new WorkflowRunner.Step("step 2")
        );

        // 第 1 次运行：前 2 步成功，第 3 步模拟断网崩溃
        AtomicInteger callsRun1 = new AtomicInteger();
        ModelClient flaky = (sys, msgs, tools) -> {
            int n = callsRun1.incrementAndGet();
            if (n == 3) {
                throw new RuntimeException("network dropped");
            }
            return new Message.Assistant("out-" + (n - 1), List.of());
        };
        WorkflowRunner runner1 = WorkflowRunner.fromFile(flaky, journalFile);
        assertThrows(RuntimeException.class, () -> runner1.run(steps));
        assertEquals(3, callsRun1.get());

        // 第 2 次运行：从磁盘恢复，前 2 步直接命中缓存，只调用模型 1 次（跑第 3 步）
        AtomicInteger callsRun2 = new AtomicInteger();
        ModelClient healthy = (sys, msgs, tools) -> {
            callsRun2.incrementAndGet();
            return new Message.Assistant("out-2", List.of());
        };
        WorkflowRunner runner2 = WorkflowRunner.fromFile(healthy, journalFile);
        List<String> outputs = runner2.run(steps);

        assertEquals(List.of("out-0", "out-1", "out-2"), outputs);
        assertEquals(1, callsRun2.get());
    }

    @Test
    void rerunsOnlyFromEditedStepForward(@TempDir Path dir) throws Exception {
        Path journalFile = dir.resolve("workflow.jsonl");
        List<WorkflowRunner.Step> v1 = List.of(
                new WorkflowRunner.Step("step 0"),
                new WorkflowRunner.Step("step 1"),
                new WorkflowRunner.Step("step 2")
        );

        ModelClient model1 = (sys, msgs, tools) -> {
            String prompt = ((Message.User) msgs.get(0)).content();
            return new Message.Assistant("v1:" + prompt, List.of());
        };
        assertEquals(List.of("v1:step 0", "v1:step 1", "v1:step 2"),
                WorkflowRunner.fromFile(model1, journalFile).run(v1));

        // 只改了 step 1：step 0 复用缓存，step 1 和 step 2 重新调用模型（共 2 次）
        List<WorkflowRunner.Step> v2 = List.of(
                new WorkflowRunner.Step("step 0"),
                new WorkflowRunner.Step("step 1 edited"),
                new WorkflowRunner.Step("step 2")
        );
        AtomicInteger callsRun2 = new AtomicInteger();
        ModelClient model2 = (sys, msgs, tools) -> {
            callsRun2.incrementAndGet();
            String prompt = ((Message.User) msgs.get(0)).content();
            return new Message.Assistant("v2:" + prompt, List.of());
        };
        List<String> outputs = WorkflowRunner.fromFile(model2, journalFile).run(v2);

        assertEquals(List.of("v1:step 0", "v2:step 1 edited", "v2:step 2"), outputs);
        assertEquals(2, callsRun2.get());
    }
}
