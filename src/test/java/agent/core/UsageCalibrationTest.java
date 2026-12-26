package agent.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UsageCalibrationTest {

    @Test
    void defaultsToOneBeforeAnyObservation() {
        UsageCalibration cal = new UsageCalibration();
        assertEquals(1.0, cal.ratio());
        assertEquals(100, cal.calibrate(100));
    }

    @Test
    void adjustsRatioFromActualPromptTokens() {
        UsageCalibration cal = new UsageCalibration();
        // 粗估 100，真实 200（中文常见 2x 低估）→ 修正系数 2.0
        cal.observe(100, 200);
        assertEquals(2.0, cal.ratio());
        assertEquals(500, cal.calibrate(250));
    }

    @Test
    void clampsExtremeRatiosAndIgnoresInvalidSamples() {
        UsageCalibration cal = new UsageCalibration();
        cal.observe(0, 500);
        assertEquals(1.0, cal.ratio());

        cal.observe(100, 1000); // raw=10.0 → clamp to 4.0
        assertEquals(UsageCalibration.MAX_RATIO, cal.ratio());

        cal.observe(1000, 10);  // raw=0.01 → clamp to 0.5
        assertEquals(UsageCalibration.MIN_RATIO, cal.ratio());
    }
}
