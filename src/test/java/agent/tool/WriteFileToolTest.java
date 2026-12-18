package agent.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WriteFileToolTest {

    @TempDir
    Path workspace;

    // 测什么：向一个新路径写入内容，文件真的出现在磁盘上，返回值带了写入信息
    @Test
    void writesANewFile() throws Exception {
        WriteFileTool tool = new WriteFileTool(workspace);

        String result = tool.execute("{\"path\":\"a.txt\",\"content\":\"hello\"}");

        assertTrue(result.contains("wrote"));
        assertEquals("hello", Files.readString(workspace.resolve("a.txt")));
    }

    // 测什么：对已存在的文件再写一次，内容被覆盖
    @Test
    void overwritesAnExistingFile() throws Exception {
        Files.writeString(workspace.resolve("b.txt"), "old");
        WriteFileTool tool = new WriteFileTool(workspace);

        tool.execute("{\"path\":\"b.txt\",\"content\":\"new\"}");

        assertEquals("new", Files.readString(workspace.resolve("b.txt")));
    }

    // 测什么：写入到还不存在的多级目录（sub/dir/c.txt），父目录被自动创建
    @Test
    void createsParentDirectories() throws Exception {
        WriteFileTool tool = new WriteFileTool(workspace);

        tool.execute("{\"path\":\"sub/dir/c.txt\",\"content\":\"x\"}");

        assertEquals("x", Files.readString(workspace.resolve("sub/dir/c.txt")));
    }

    // 测什么：用 ../ 跳出工作目录，被拦截
    @Test
    void pathEscapeIsRejected() {
        WriteFileTool tool = new WriteFileTool(workspace);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> tool.execute("{\"path\":\"../evil.txt\",\"content\":\"x\"}"));
        assertTrue(e.getMessage().contains("escapes workspace"));
    }

    // 测什么：JSON 里没有 path 字段，抛异常
    @Test
    void missingPathArgumentThrows() {
        WriteFileTool tool = new WriteFileTool(workspace);

        assertThrows(IllegalArgumentException.class, () -> tool.execute("{\"content\":\"x\"}"));
    }

    // 测什么：这个工具声明自己是破坏性的（destructive() 为 true）
    @Test
    void declaresItselfDestructive() {
        assertTrue(new WriteFileTool(workspace).destructive());
    }
}
