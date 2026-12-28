package agent.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShellToolTest {

    @TempDir
    Path workspace;

    private static boolean windows() {
        return System.getProperty("os.name").toLowerCase().contains("win");
    }

    // 测什么：正常命令执行成功，返回 exit=0 和命令的输出
    @Test
    void successfulCommandReturnsExitZeroAndOutput() throws Exception {
        ShellTool tool = new ShellTool(workspace, Duration.ofSeconds(5));
        String command = windows() ? "echo hello" : "echo hello";

        String result = tool.execute("{\"command\":\"" + command + "\"}");

        assertTrue(result.startsWith("exit=0"));
        assertTrue(result.contains("hello"));
    }

    // 测什么：命令失败（非零退出码）不抛异常，错误信息原样返回给模型看
    @Test
    void failingCommandDoesNotThrow() throws Exception {
        ShellTool tool = new ShellTool(workspace, Duration.ofSeconds(5));
        String command = windows() ? "dir no_such_file_xyz" : "ls no_such_file_xyz";

        String result = tool.execute("{\"command\":\"" + command + "\"}");

        assertTrue(result.startsWith("exit="));
        assertTrue(!result.startsWith("exit=0"));
    }

    // 测什么：命令在指定的工作目录下执行（创建一个文件验证）
    @Test
    void runsInsideTheWorkspace() throws Exception {
        ShellTool tool = new ShellTool(workspace, Duration.ofSeconds(5));
        String command = windows()
                ? "echo hi> created-by-test.txt"
                : "echo hi > created-by-test.txt";

        tool.execute("{\"command\":\"" + command + "\"}");

        assertTrue(java.nio.file.Files.exists(workspace.resolve("created-by-test.txt")));
    }

    // 测什么：超过 timeout 的命令被中止，返回超时错误而不是一直卡住
    @Test
    void longRunningCommandTimesOut() throws Exception {
        ShellTool tool = new ShellTool(workspace, Duration.ofSeconds(2));
        String command = windows() ? "ping -n 20 127.0.0.1" : "sleep 20";
        long start = System.currentTimeMillis();

        String result = tool.execute("{\"command\":\"" + command + "\"}");

        assertTrue(result.contains("timed out"));
        assertTrue(System.currentTimeMillis() - start < 10_000);
    }

    // 测什么：JSON 里没有 command 字段，抛异常
    @Test
    void missingCommandArgumentThrows() {
        ShellTool tool = new ShellTool(workspace, Duration.ofSeconds(5));

        assertThrows(IllegalArgumentException.class, () -> tool.execute("{}"));
    }

    // 测什么：这个工具声明自己有破坏性（destructive() 为 true）
    @Test
    void declaresItselfDestructive() {
        assertTrue(new ShellTool(workspace, Duration.ofSeconds(5)).destructive());
    }

    // 测什么：大量输出被截断到 50000 字符以内并带说明
    @Test
    void largeOutputIsTruncated() throws Exception {
        ShellTool tool = new ShellTool(workspace, Duration.ofSeconds(10));
        // 生成约 60000 字符的输出：1000 行、每行 60 个字符
        String command = windows()
                ? "for /l %i in (1,1,1000) do @echo xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx"
                : "for i in $(seq 1000); do echo xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx; done";

        String result = tool.execute("{\"command\":\"" + command + "\"}");

        assertTrue(result.contains("chars truncated"));
    }
}
