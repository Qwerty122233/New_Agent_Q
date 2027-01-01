package agent.core;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaskSchedulerTest {

    @Test
    void parseIntervalAcceptsValidUnits() {
        assertEquals(Duration.ofSeconds(10), TaskScheduler.parseInterval("10s"));
        assertEquals(Duration.ofMinutes(5), TaskScheduler.parseInterval(" 5M "));
        assertEquals(Duration.ofHours(1), TaskScheduler.parseInterval("1h"));
        assertEquals(Duration.ofDays(2), TaskScheduler.parseInterval("2d"));
    }

    @Test
    void parseIntervalRejectsInvalidInputs() {
        assertThrows(IllegalArgumentException.class, () -> TaskScheduler.parseInterval(null));
        assertThrows(IllegalArgumentException.class, () -> TaskScheduler.parseInterval("   "));
        assertThrows(IllegalArgumentException.class, () -> TaskScheduler.parseInterval("0s"));
        assertThrows(IllegalArgumentException.class, () -> TaskScheduler.parseInterval("-5s"));
        assertThrows(IllegalArgumentException.class, () -> TaskScheduler.parseInterval("10"));
        assertThrows(IllegalArgumentException.class, () -> TaskScheduler.parseInterval("3w"));
        assertThrows(IllegalArgumentException.class, () -> TaskScheduler.parseInterval("abc"));
    }

    @Test
    void scheduleListAndCancelJobs() {
        try (TaskScheduler scheduler = new TaskScheduler(p -> {})) {
            TaskScheduler.Job j1 = scheduler.schedule(Duration.ofMinutes(1), "检查日志");
            TaskScheduler.Job j2 = scheduler.schedule(Duration.ofHours(1), "总结进度");

            assertEquals("job-1", j1.id());
            assertEquals("job-2", j2.id());
            assertEquals(2, scheduler.list().size());

            assertTrue(scheduler.cancel(j1.id()));
            assertFalse(scheduler.cancel(j1.id()));
            assertEquals(1, scheduler.list().size());
            assertEquals(j2.id(), scheduler.list().getFirst().id());

            assertEquals(1, scheduler.cancelAll());
            assertTrue(scheduler.list().isEmpty());
        }
    }

    @Test
    void scheduleRejectsInvalidArguments() {
        try (TaskScheduler scheduler = new TaskScheduler(p -> {})) {
            assertThrows(IllegalArgumentException.class, () -> scheduler.schedule(null, "hi"));
            assertThrows(IllegalArgumentException.class, () -> scheduler.schedule(Duration.ZERO, "hi"));
            assertThrows(IllegalArgumentException.class, () -> scheduler.schedule(Duration.ofSeconds(-1), "hi"));
            assertThrows(IllegalArgumentException.class, () -> scheduler.schedule(Duration.ofSeconds(1), "  "));
        }
    }

    @Test
    void firesPeriodicallyAndStopsAfterCancel() throws InterruptedException {
        List<String> received = new CopyOnWriteArrayList<>();
        CountDownLatch twoTicks = new CountDownLatch(2);

        try (TaskScheduler scheduler = new TaskScheduler(prompt -> {
            received.add(prompt);
            twoTicks.countDown();
        })) {
            TaskScheduler.Job job = scheduler.schedule(Duration.ofMillis(25), "ping");
            assertTrue(twoTicks.await(2, TimeUnit.SECONDS), "expected at least 2 scheduled ticks");
            assertTrue(scheduler.cancel(job.id()));

            int countAtCancel = received.size();
            Thread.sleep(100);
            assertEquals(countAtCancel, received.size(), "canceled job should stop firing");
            assertTrue(received.stream().allMatch("ping"::equals));
        }
    }

    @Test
    void sinkFailureDoesNotStopFutureTicks() throws InterruptedException {
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch secondTick = new CountDownLatch(2);
        List<String> warnings = new CopyOnWriteArrayList<>();
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "test-scheduler");
            t.setDaemon(true);
            return t;
        });

        try (TaskScheduler scheduler = new TaskScheduler(executor, prompt -> {
            int n = calls.incrementAndGet();
            secondTick.countDown();
            if (n == 1) {
                throw new RuntimeException("boom");
            }
        }, warnings::add)) {
            scheduler.schedule(Duration.ofMillis(25), "check");
            assertTrue(secondTick.await(2, TimeUnit.SECONDS), "scheduler should keep firing after failure");
            assertFalse(warnings.isEmpty(), "failure should be reported via warn callback");
        }
    }
}
