package agent.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompactionEconomicsTest {

    @Test
    void rejectsNonPositiveSavingAndDefersWhenWarmPrefixIsExpensive() {
        CompactionEconomics econ = new CompactionEconomics(10.0);

        // archive(800) < memo(1000) → 净节省为负
        var neg = econ.decide(30_000, 64_000, 800, 50);
        assertFalse(neg.compact());
        assertEquals("non_positive_saving", neg.reason());

        // 剩 2 次请求不足以挣回 10x 暖前缀重读溢价
        var deferred = econ.decide(30_000, 64_000, 10_000, 2);
        assertFalse(deferred.compact());
        assertEquals("deferred_economic", deferred.reason());
    }

    @Test
    void forcesCompactionInWindowProtectionAndTracksCarriedDebt() {
        CompactionEconomics econ = new CompactionEconomics(10.0);

        var forced = econ.decide(50_000, 64_000, 20_000, 1);
        assertTrue(forced.compact());
        assertEquals("window_protection", forced.reason());

        econ.recordCompacted(10_000);
        assertTrue(econ.carriedDebtTokens() > 0);
        var debtDeferred = econ.decide(30_000, 64_000, 10_000, 5);
        assertFalse(debtDeferred.compact());
        assertEquals("deferred_carried_debt", debtDeferred.reason());
    }
}
