package agent.tool;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

// 持久后台 Shell 会话管理器（框架版，对照 wudao core/src/tools/persistent-shell.ts）：
// 核心约束：
//   1) 永不把 PID 落盘，只在内存中持有 Process 句柄，标识统一使用 ShellRecord.create(...) 生成的 identity。
//   2) 后台命令输出通过守护线程持续采集，并用 ShellRecord.capOutput 做双端封顶，防止内存无限膨胀。
//   3) 所有操作（start / poll / stop / list）都是清晰的生命周期边界；close() 负责退出时统一清理子进程。
public final class PersistentShellManager implements AutoCloseable {

    public enum Status {
        RUNNING,
        EXITED,
        STOPPED
    }

    public record Snapshot(String id, String command, Status status, Integer exitCode, String output) {
    }

    private static final class Session {
        final ShellRecord.Record record;
        final Process process;
        final StringBuilder output = new StringBuilder();
        final int maxChars;
        volatile boolean stoppedByUser = false;

        Session(ShellRecord.Record record, Process process, int maxChars) {
            this.record = record;
            this.process = process;
            this.maxChars = maxChars;
        }

        synchronized void appendOutput(char[] buf, int len) {
            output.append(buf, 0, len);
            if (output.length() > maxChars) {
                String capped = ShellRecord.capOutput(output.toString(), maxChars);
                output.setLength(0);
                output.append(capped);
            }
        }

        synchronized String outputText() {
            return output.toString();
        }

        Snapshot snapshot() {
            if (stoppedByUser) {
                Integer code = process.isAlive() ? null : process.exitValue();
                return new Snapshot(record.identity(), record.command(), Status.STOPPED, code, outputText());
            }
            if (process.isAlive()) {
                return new Snapshot(record.identity(), record.command(), Status.RUNNING, null, outputText());
            }
            return new Snapshot(record.identity(), record.command(), Status.EXITED, process.exitValue(), outputText());
        }
    }

    private static final int DEFAULT_MAX_CHARS = 50_000;

    private final Path root;
    private final int maxChars;
    private final Map<String, Session> sessions = new LinkedHashMap<>();

    public PersistentShellManager(Path root) {
        this(root, DEFAULT_MAX_CHARS);
    }

    public PersistentShellManager(Path root, int maxChars) {
        this.root = root.toAbsolutePath().normalize();
        this.maxChars = Math.max(128, maxChars);
    }

    // 启动后台命令并立即返回会话快照（不阻塞等待命令结束）。
    public Snapshot start(String command) throws IOException {
        if (command == null || command.isBlank()) {
            throw new IllegalArgumentException("command is required");
        }
        String trimmed = command.trim();//去掉命令前后多余空格
        boolean windows = System.getProperty("os.name").toLowerCase().contains("win");
        ProcessBuilder builder = windows
                ? new ProcessBuilder("cmd.exe", "/c", trimmed)
                : new ProcessBuilder("sh", "-c", trimmed);//选择windows还是linux/mac
        builder.directory(root.toFile());
        builder.redirectErrorStream(true);//把错误输出(stderr)合并到正常输出(stdout)
        Process process = builder.start();
        //生成高精度时间戳生成一条记录
        ShellRecord.Record record = ShellRecord.create(trimmed, System.nanoTime());
        //把record、句柄process  打包成一个Session  存进管理器里面
        Session session = new Session(record, process, maxChars);
        //
        startReaderThread(session);
        //加锁登记到会话表  把新建的session存进sessionsMap  直接可以通过id找到
        synchronized (this) {
            sessions.put(record.identity(), session);
        }
        //返回一个只读快照
        return session.snapshot();
    }

    // 非阻塞查看指定后台会话的当前状态与封顶输出。
    public Snapshot poll(String id) {
        return requireSession(id).snapshot();
    }

    // 强制终止指定后台会话及其子进程树，并返回最终快照。
    public Snapshot stop(String id) {
        Session session = requireSession(id);
        session.stoppedByUser = true;
        terminateProcess(session.process);
        return session.snapshot();
    }

    public synchronized List<Snapshot> list() {
        List<Snapshot> result = new ArrayList<>(sessions.size());
        for (Session s : sessions.values()) {
            result.add(s.snapshot());
        }
        return result;
    }

    @Override
    public void close() {
        List<Session> snapshot;
        synchronized (this) {
            snapshot = new ArrayList<>(sessions.values());
        }
        for (Session session : snapshot) {
            if (session.process.isAlive()) {
                session.stoppedByUser = true;
                terminateProcess(session.process);
            }
        }
    }
    //任务 id 安全地从 sessions Map 里查出对应的 Session 对象
    private Session requireSession(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("session id is required");
        }
        Session session;
        synchronized (this) {
            session = sessions.get(id.trim());
        }
        if (session == null) {
            throw new IllegalArgumentException("unknown session id: " + id);
        }
        return session;
    }
    //Java Process 对象   操作那个后台操作系统子进程的“遥控器”——只在内存里拿着它，不把 PID 写盘。
    private static void startReaderThread(Session session) {
        Charset charset = Charset.forName(System.getProperty("native.encoding", "UTF-8"));//拿到操作系统“本地默认”的字符编码
        Thread reader = new Thread(() -> {
            try (InputStreamReader in = new InputStreamReader(session.process.getInputStream(), charset)) {
                char[] buf = new char[1024];
                int n;
                while ((n = in.read(buf)) != -1) {
                    session.appendOutput(buf, n);
                }//放入session缓冲区中
            } catch (IOException ignored) {
                // 进程被终止时流会关闭，直接结束采集线程
            }
        }, "bg-shell-" + session.record.identity());//第一参：这个线程启动之后要干的活，第二参：给这个线程起的名字
        reader.setDaemon(true);//标记为守护线程   就是不阻拦JVM退出
        reader.start();//在java中只要是new Thread()创建出的线程  就必须调用.start()才会真正开新线程跑起来
        //因为new Thread()只是在内存里面把线程对象造好 还没有启动这时候
    }
    //安全、彻底地强杀一个后台 shell 进程及其所有子孙进程
    private static void terminateProcess(Process process) {
        if (!process.isAlive()) {
            return;
        }
        process.descendants().forEach(ProcessHandle::destroyForcibly);//先把process下面拉起来的所有子孙进程全部杀掉
        process.destroyForcibly();//再杀掉process本身
        try {
            process.waitFor(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            //catch (InterruptedException e) 之后中断标记被 JVM 清掉了
            Thread.currentThread().interrupt();
        }
    }
}
