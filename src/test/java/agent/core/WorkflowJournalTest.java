package agent.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class WorkflowJournalTest {

    @Test
    void replaysConcurrentEntriesByCallSeqOrder() {
        WorkflowJournal journal = new WorkflowJournal();
        // 模拟并发完成顺序乱序（seq=2 先完成，seq=0 后完成）
        journal.append(2, "k2", "out2");
        journal.append(0, "k0", "out0");
        journal.append(1, "k1", "out1");

        List<String> outputs = journal.replayInOrder().stream()
                .map(WorkflowJournal.Entry::output)
                .toList();
        assertEquals(List.of("out0", "out1", "out2"), outputs);
    }

    @Test
    void truncatesFromFirstMismatchedKeyAfterScriptEdit() {
        WorkflowJournal journal = new WorkflowJournal();
        String k0 = WorkflowJournal.contentKey("step0", "{}");
        String k1 = WorkflowJournal.contentKey("step1", "{}");
        String k2 = WorkflowJournal.contentKey("step2", "{}");
        journal.append(0, k0, "out0");
        journal.append(1, k1, "out1");
        journal.append(2, k2, "out2");

        // 脚本改了 step1，只保留合法前缀 step0
        String k1Changed = WorkflowJournal.contentKey("step1-modified", "{}");
        List<WorkflowJournal.Entry> reusable = journal.truncateOnMismatch(List.of(k0, k1Changed, k2));

        assertEquals(1, reusable.size());
        assertEquals("out0", reusable.get(0).output());
    }
}
