package agent.core;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 定时调度器（对应 /loop <interval> <prompt>）：
// 不依赖 AgentLoop / UI / Provider，只负责按周期把任务 prompt 投递给 sink，由外层在空闲时注入主循环。
public final class TaskScheduler implements AutoCloseable {

    private static final Pattern INTERVAL_PATTERN = Pattern.compile("^(\\d+)([smhd])$");

    public record Job(String id, Duration interval, String prompt, long runCount, Instant nextRunAt) {
    }

    private static final class Entry {
        final String id;
        final Duration interval;
        final String prompt;
        final AtomicLong runCount = new AtomicLong();
        volatile Instant nextRunAt;
        ScheduledFuture<?> future;

        Entry(String id, Duration interval, String prompt, Instant nextRunAt) {
            this.id = id;
            this.interval = interval;
            this.prompt = prompt;
            this.nextRunAt = nextRunAt;
        }

        Job snapshot() {
            return new Job(id, interval, prompt, runCount.get(), nextRunAt);
        }
    }

    private final ScheduledExecutorService executor;
    private final Consumer<String> sink;
    private final Consumer<String> warn;
    private final AtomicInteger seq = new AtomicInteger();
    private final Map<String, Entry> jobs = new LinkedHashMap<>();

    public TaskScheduler(Consumer<String> sink) {
        this(defaultExecutor(), sink, null);
    }

    public TaskScheduler(ScheduledExecutorService executor, Consumer<String> sink, Consumer<String> warn) {
        this.executor = Objects.requireNonNull(executor, "executor");
        this.sink = Objects.requireNonNull(sink, "sink");
        this.warn = warn == null ? msg -> {} : warn;
    }

    private static ScheduledExecutorService defaultExecutor() {
        return Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "task-scheduler");
            t.setDaemon(true);
            return t;
        });
    }

    // 解析简洁周期表达式：如 10s、5m、1h、2d（大小写不敏感，只允许正整数）。
    public static Duration parseInterval(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("周期不能为空，示例: 30s / 5m / 1h / 1d");
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        Matcher m = INTERVAL_PATTERN.matcher(normalized);
        //只有像 "10s"、"5m"、"2h"、"1d" 这样整串刚好是“纯数字紧跟一个 s/m/h/d”，m.matches() 才会返回 true
        if (!m.matches()) {
            throw new IllegalArgumentException("无效周期 \"" + raw + "\"，支持格式: <正整数><s|m|h|d>");
        }
        long value;
        try {
            value = Long.parseLong(m.group(1));//把正则第 1 组抓出来的数字字符串（比如 "30"），转成 Java 的长整型数字 long（30L）。
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("周期数值过大: " + raw);
        }
        if (value <= 0) {
            throw new IllegalArgumentException("周期必须大于 0: " + raw);
        }
        return switch (m.group(2)) {
            case "s" -> Duration.ofSeconds(value);
            case "m" -> Duration.ofMinutes(value);
            case "h" -> Duration.ofHours(value);
            case "d" -> Duration.ofDays(value);
            default -> throw new IllegalArgumentException("未知单位: " + m.group(2));
        };
    }

    public Job schedule(Duration interval, String prompt) {
        if (interval == null || interval.isZero() || interval.isNegative()) {
            throw new IllegalArgumentException("周期必须大于 0");
        }
        if (prompt == null || prompt.isBlank()) {
            throw new IllegalArgumentException("任务内容不能为空");
        }
        long periodMs = Math.max(1L, interval.toMillis());
        String id = "job-" + seq.incrementAndGet();
        String trimmedPrompt = prompt.trim();
        Entry entry = new Entry(id, interval, trimmedPrompt, Instant.now().plus(interval));
        synchronized (this) {
            entry.future = executor.scheduleAtFixedRate(() -> {
                try {
                    entry.runCount.incrementAndGet();
                    entry.nextRunAt = Instant.now().plus(interval);
                    sink.accept(trimmedPrompt);
                } catch (Throwable t) {
                    // 捕获所有异常，避免 ScheduledExecutorService 静默停掉后续周期执行
                    warn.accept("[loop warning] " + id + " failed: " + t.getMessage());
                }
            }, periodMs, periodMs, TimeUnit.MILLISECONDS);
            jobs.put(id, entry);
        }
        return entry.snapshot();
    }

    public boolean cancel(String id) {
        if (id == null || id.isBlank()) {
            return false;
        }
        Entry removed;
        synchronized (this) {
            removed = jobs.remove(id.trim());
        }
        if (removed == null) {
            return false;
        }
        if (removed.future != null) {
            removed.future.cancel(false);
        }
        return true;
    }

    public int cancelAll() {
        List<Entry> snapshot;
        synchronized (this) {
            snapshot = new ArrayList<>(jobs.values());
            jobs.clear();
        }
        for (Entry entry : snapshot) {
            if (entry.future != null) {
                entry.future.cancel(false);
            }
        }
        return snapshot.size();
    }

    public synchronized List<Job> list() {
        List<Job> result = new ArrayList<>(jobs.size());
        for (Entry entry : jobs.values()) {
            result.add(entry.snapshot());
        }
        return result;
    }

    @Override
    public void close() {
        cancelAll();
        executor.shutdownNow();
    }
}
