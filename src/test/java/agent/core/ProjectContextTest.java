package agent.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProjectContextTest {

    @Test
    void returnsEmptyWhenAgentsMdMissing(@TempDir Path dir) {
        assertEquals("", ProjectContext.load(dir));
    }

    @Test
    void wrapsAgentsMdContent(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("AGENTS.md"), "Use m.cmd test.\n");
        String loaded = ProjectContext.load(dir);
        assertTrue(loaded.contains("<project-context source=\"AGENTS.md\">"));
        assertTrue(loaded.contains("Use m.cmd test."));
        assertTrue(loaded.contains("</project-context>"));
    }

    @Test
    void truncatesOversizedAgentsMd(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("AGENTS.md"), "a".repeat(200));
        String loaded = ProjectContext.load(dir, 50);
        assertTrue(loaded.contains("...[truncated]"));
        assertTrue(loaded.contains("a".repeat(50)));
    }
}
