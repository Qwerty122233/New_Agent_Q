package agent.tool;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShellRecordTest {

    @Test
    void identityIsDeterministicFromCommandAndCreatedAt() {
        var r1 = ShellRecord.create("mvn test", 1000L);
        var r2 = ShellRecord.create("mvn test", 1000L);
        var r3 = ShellRecord.create("mvn test", 1001L);

        assertEquals(r1.identity(), r2.identity());
        assertNotEquals(r1.identity(), r3.identity());
        assertTrue(r1.identity().startsWith("sh-"));
    }

    @Test
    void capsLongOutputToHeadAndTailWindow() {
        String longText = "HEAD_" + "x".repeat(500) + "_TAIL";
        String capped = ShellRecord.capOutput(longText, 20);

        assertTrue(capped.startsWith("HEAD_"));
        assertTrue(capped.endsWith("_TAIL"));
        assertTrue(capped.contains("chars truncated"));
    }
}
