package agent.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PersistentShellManagerTest {

    @TempDir
    Path tempDir;

    @Test
    void startAndPollShortCommandUntilExited() throws Exception {
        try (PersistentShellManager manager = new PersistentShellManager(tempDir)) {
            PersistentShellManager.Snapshot started = manager.start("echo hello-bg");
            assertTrue(started.id().startsWith("sh-"));

            PersistentShellManager.Snapshot polled = awaitExit(manager, started.id(), 3000);
            assertEquals(PersistentShellManager.Status.EXITED, polled.status());
            assertEquals(0, polled.exitCode());
            assertTrue(polled.output().contains("hello-bg"), "unexpected output: " + polled.output());
        }
    }

    @Test
    void stopTerminatesRunningSession() throws Exception {
        boolean windows = System.getProperty("os.name").toLowerCase().contains("win");
        String longCmd = windows ? "ping -n 30 127.0.0.1 >nul" : "sleep 30";

        try (PersistentShellManager manager = new PersistentShellManager(tempDir)) {
            PersistentShellManager.Snapshot started = manager.start(longCmd);
            assertEquals(PersistentShellManager.Status.RUNNING, started.status());

            PersistentShellManager.Snapshot stopped = manager.stop(started.id());
            assertEquals(PersistentShellManager.Status.STOPPED, stopped.status());
            assertEquals(1, manager.list().size());
        }
    }

    @Test
    void rejectsUnknownSessionIdAndBlankCommand() {
        try (PersistentShellManager manager = new PersistentShellManager(tempDir)) {
            assertThrows(IllegalArgumentException.class, () -> manager.start("   "));
            assertThrows(IllegalArgumentException.class, () -> manager.poll("missing-id"));
            assertThrows(IllegalArgumentException.class, () -> manager.stop("missing-id"));
        }
    }

    @Test
    void bgShellToolHandlesListAndUnknownAction() throws Exception {
        try (PersistentShellManager manager = new PersistentShellManager(tempDir)) {
            BgShellTool tool = new BgShellTool(manager);
            assertTrue(tool.destructive());
            assertEquals("(no background shell sessions)", tool.execute("{\"action\":\"list\"}"));
            assertThrows(IllegalArgumentException.class, () -> tool.execute("{\"action\":\"bogus\"}"));
        }
    }

    private static PersistentShellManager.Snapshot awaitExit(PersistentShellManager manager, String id, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        PersistentShellManager.Snapshot s = manager.poll(id);
        while (s.status() == PersistentShellManager.Status.RUNNING && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
            s = manager.poll(id);
        }
        return s;
    }
}
