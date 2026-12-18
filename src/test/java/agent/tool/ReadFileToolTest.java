package agent.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReadFileToolTest {

    // JUnit 自动为每个测试创建一个临时目录，测试结束后删除，不会碰到真实文件
    @TempDir
    Path workspace;

    // 测什么：读一个存在的文件，返回它的完整内容
    @Test
    void readsAnExistingFile() throws Exception {
        Files.writeString(workspace.resolve("hello.txt"), "hello world");
        ReadFileTool tool = new ReadFileTool(workspace);

        assertEquals("hello world", tool.execute("{\"path\":\"hello.txt\"}"));
    }

    // 测什么：读不存在的文件，抛 IllegalArgumentException
    @Test
    void missingFileThrows() {
        ReadFileTool tool = new ReadFileTool(workspace);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> tool.execute("{\"path\":\"no-such.txt\"}"));
        assertTrue(e.getMessage().contains("file not found"));
    }

    // 测什么：用 ../ 跳出工作目录，被拦截并抛异常（安全检查）
    @Test
    void pathEscapeIsRejected() {
        ReadFileTool tool = new ReadFileTool(workspace);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> tool.execute("{\"path\":\"../outside.txt\"}"));
        assertTrue(e.getMessage().contains("escapes workspace"));
    }

    // 测什么：JSON 里没有 path 字段，抛异常
    @Test
    void missingPathArgumentThrows() {
        ReadFileTool tool = new ReadFileTool(workspace);

        assertThrows(IllegalArgumentException.class, () -> tool.execute("{}"));
    }

    // 测什么：文件超过 50000 字符时，内容被截断并带说明
    @Test
    void longContentIsTruncated() throws Exception {
        Files.writeString(workspace.resolve("big.txt"), "x".repeat(60_000));
        ReadFileTool tool = new ReadFileTool(workspace);

        String result = tool.execute("{\"path\":\"big.txt\"}");

        assertTrue(result.length() < 60_000);
        assertTrue(result.contains("[truncated:"));
    }

    // 测什么：这个工具声明自己是只读的（readOnly() 为 true）
    @Test
    void declaresItselfReadOnly() {
        assertTrue(new ReadFileTool(workspace).readOnly());
    }
}
