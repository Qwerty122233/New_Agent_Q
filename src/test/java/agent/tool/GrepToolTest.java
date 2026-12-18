package agent.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GrepToolTest {

    @TempDir
    Path workspace;

    private void writeFile(String name, String content) throws Exception {
        Path file = workspace.resolve(name);
        Files.createDirectories(file.getParent() == null ? workspace : file.getParent());
        Files.writeString(file, content);
    }

    // 测什么：命中行以 "文件:行号:内容" 格式返回
    @Test
    void findsMatchingLines() throws Exception {
        writeFile("a.txt", "first\nsecond match\nthird\n");
        GrepTool tool = new GrepTool(workspace);

        String result = tool.execute("{\"pattern\":\"match\"}");

        assertEquals("a.txt:2:second match", result);
    }

    // 测什么：正则语法错误被转成友好的 invalid regex 报错
    @Test
    void invalidRegexIsRejected() {
        GrepTool tool = new GrepTool(workspace);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> tool.execute("{\"pattern\":\"[\"}"));
        assertTrue(e.getMessage().contains("invalid regex"));
    }

    // 测什么：path 限定单文件时，只搜那个文件
    @Test
    void pathLimitsSearch() throws Exception {
        writeFile("a.txt", "needle here\n");
        writeFile("b.txt", "needle too\n");
        GrepTool tool = new GrepTool(workspace);

        String result = tool.execute("{\"pattern\":\"needle\",\"path\":\"a.txt\"}");

        assertEquals("a.txt:1:needle here", result);
        assertTrue(!result.contains("b.txt"));
    }

    // 测什么：path 用 ../ 跳出工作区被拦截
    @Test
    void pathEscapeIsRejected() {
        GrepTool tool = new GrepTool(workspace);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> tool.execute("{\"pattern\":\"x\",\"path\":\"../\"}"));
        assertTrue(e.getMessage().contains("escapes workspace"));
    }

    // 测什么：path 指向不存在的路径报错
    @Test
    void missingPathIsRejected() {
        GrepTool tool = new GrepTool(workspace);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> tool.execute("{\"pattern\":\"x\",\"path\":\"ghost\"}"));
        assertTrue(e.getMessage().contains("path not found"));
    }

    // 测什么：什么都匹配不到时返回 no matches
    @Test
    void noMatchesReturnsMessage() throws Exception {
        writeFile("a.txt", "hello\n");
        GrepTool tool = new GrepTool(workspace);

        assertEquals("no matches", tool.execute("{\"pattern\":\"zzz\"}"));
    }

    // 测什么：这个工具声明自己是只读的
    @Test
    void declaresItselfReadOnly() {
        assertTrue(new GrepTool(workspace).readOnly());
    }
}
