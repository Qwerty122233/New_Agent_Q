package agent.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EditToolTest {

    @TempDir
    Path workspace;

    private Path writeFile(String name, String content) throws Exception {
        Path file = workspace.resolve(name);
        Files.writeString(file, content);
        return file;
    }

    // 测什么：old_string 恰好出现一次时被替换，文件其他内容原封不动
    @Test
    void replacesUniqueOccurrence() throws Exception {
        Path file = writeFile("a.txt", "hello world\nkeep this\n");
        EditTool tool = new EditTool(workspace);

        String result = tool.execute("{\"path\":\"a.txt\",\"old_string\":\"world\",\"new_string\":\"java\"}");

        assertEquals("replaced 1 occurrence in a.txt", result);
        assertEquals("hello java\nkeep this\n", Files.readString(file));
    }

    // 测什么：old_string 在文件里不存在，报错 not found
    @Test
    void missingOldStringIsRejected() throws Exception {
        writeFile("a.txt", "hello world");
        EditTool tool = new EditTool(workspace);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> tool.execute("{\"path\":\"a.txt\",\"old_string\":\"nope\",\"new_string\":\"x\"}"));
        assertTrue(e.getMessage().contains("not found"));
    }

    // 测什么：old_string 出现多次，报错 not unique 且带次数提示
    @Test
    void nonUniqueOldStringIsRejected() throws Exception {
        Path file = writeFile("a.txt", "a-b-a-b");
        EditTool tool = new EditTool(workspace);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> tool.execute("{\"path\":\"a.txt\",\"old_string\":\"a\",\"new_string\":\"x\"}"));
        assertTrue(e.getMessage().contains("not unique"));
        assertTrue(e.getMessage().contains("2 times"));
        assertEquals("a-b-a-b", Files.readString(file));
    }

    // 测什么：目标文件不存在，报错 file not found（edit 不能静默建文件）
    @Test
    void missingFileIsRejected() {
        EditTool tool = new EditTool(workspace);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> tool.execute("{\"path\":\"ghost.txt\",\"old_string\":\"a\",\"new_string\":\"b\"}"));
        assertTrue(e.getMessage().contains("file not found"));
    }

    // 测什么：edit 声明自己不是破坏性的（局部替换有 git 兜底，gate 放行）
    @Test
    void declaresItselfNonDestructive() {
        assertTrue(!new EditTool(workspace).destructive());
    }
}
