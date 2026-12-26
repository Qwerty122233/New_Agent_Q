package agent.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SummaryGuardTest {

    @Test
    void rejectsEmptyOrToolCallSummary() {
        assertInstanceOf(SummaryGuard.Verdict.Bail.class, SummaryGuard.checkReply("", false));
        assertInstanceOf(SummaryGuard.Verdict.Bail.class, SummaryGuard.checkReply("   ", false));
        assertInstanceOf(SummaryGuard.Verdict.Bail.class, SummaryGuard.checkReply(null, false));
        assertInstanceOf(SummaryGuard.Verdict.Bail.class, SummaryGuard.checkReply("ok", true));
        assertInstanceOf(SummaryGuard.Verdict.Accept.class, SummaryGuard.checkReply("## 目标\n...", false));
    }

    @Test
    void rejectsNonPositiveSaving() {
        assertTrue(SummaryGuard.isWorthCompacting(1000, 300));
        assertFalse(SummaryGuard.isWorthCompacting(500, 500));
        assertFalse(SummaryGuard.isWorthCompacting(500, 800));
        assertFalse(SummaryGuard.isWorthCompacting(500, 0));
    }
}
