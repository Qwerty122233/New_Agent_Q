package agent.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GlobToolTest {

    @TempDir
    Path workspace;

    // 测什么：单层通配符 * 只匹配当前层的文件
    @Test
    void starMatchesCurrentDirectory() throws Exception {
        Files.writeString(workspace.resolve("a.java"), "");
        Files.writeString(workspace.resolve("b.java"), "");
        Files.writeString(workspace.resolve("c.txt"), "");
        GlobTool tool = new GlobTool(workspace);

        String result = tool.execute("{\"pattern\":\"*.java\"}");

        assertTrue(result.contains("a.java"));
        assertTrue(result.contains("b.java"));
        assertTrue(!result.contains("c.txt"));
    }

    // 测什么：** 跨目录匹配任意深度的文件；
    // 注意 Java glob 的怪癖：**/*.java 不匹配顶层文件（**/ 要求真的跨一个目录），
    // 要连顶层一起匹配得写 **.java（不带斜杠）
    @Test
    void doubleStarMatchesAtAnyDepth() throws Exception {
        Files.createDirectories(workspace.resolve("sub/dir"));
        Files.writeString(workspace.resolve("top.java"), "");
        Files.writeString(workspace.resolve("sub/mid.java"), "");
        Files.writeString(workspace.resolve("sub/dir/deep.java"), "");
        Files.writeString(workspace.resolve("sub/dir/deep.txt"), "");
        GlobTool tool = new GlobTool(workspace);

        String result = tool.execute("{\"pattern\":\"**/*.java\"}");

        assertTrue(!result.contains("top.java"));
        assertTrue(result.contains(Path.of("sub", "mid.java").toString()));
        assertTrue(result.contains(Path.of("sub", "dir", "deep.java").toString()));
        assertTrue(!result.contains("deep.txt"));

        String all = tool.execute("{\"pattern\":\"**.java\"}");
        assertTrue(all.contains("top.java"));
        assertTrue(all.contains(Path.of("sub", "dir", "deep.java").toString()));
    }

    // 测什么：指定子目录前缀的模式，只搜那个子树
    @Test
    void patternWithDirectoryPrefix() throws Exception {
        Files.createDirectories(workspace.resolve("src"));
        Files.writeString(workspace.resolve("src/App.java"), "");
        Files.writeString(workspace.resolve("Other.java"), "");
        GlobTool tool = new GlobTool(workspace);

        String result = tool.execute("{\"pattern\":\"src/*.java\"}");

        assertTrue(result.contains("App.java"));
        assertTrue(!result.contains("Other.java"));
    }

    // 测什么：结果按字母序排列
    @Test
    void resultsAreSorted() throws Exception {
        Files.writeString(workspace.resolve("z.txt"), "");
        Files.writeString(workspace.resolve("a.txt"), "");
        Files.writeString(workspace.resolve("m.txt"), "");
        GlobTool tool = new GlobTool(workspace);

        String result = tool.execute("{\"pattern\":\"*.txt\"}");

        assertTrue(result.indexOf("a.txt") < result.indexOf("m.txt"));
        assertTrue(result.indexOf("m.txt") < result.indexOf("z.txt"));
    }

    // 测什么：目录不匹配——只有文件被收集
    @Test
    void directoriesAreNotMatched() throws Exception {
        Files.createDirectories(workspace.resolve("somedir"));
        GlobTool tool = new GlobTool(workspace);

        String result = tool.execute("{\"pattern\":\"*\"}");

        assertEquals("no matches", result);
    }

    // 测什么：什么都匹配不到时返回 "no matches"
    @Test
    void noMatchesReturnsMessage() throws Exception {
        Files.writeString(workspace.resolve("a.txt"), "");
        GlobTool tool = new GlobTool(workspace);

        assertEquals("no matches", tool.execute("{\"pattern\":\"*.xyz\"}"));
    }

    // 测什么：pattern 为空或缺失时抛异常
    @Test
    void missingPatternThrows() {
        GlobTool tool = new GlobTool(workspace);

        assertThrows(IllegalArgumentException.class, () -> tool.execute("{}"));
        assertThrows(IllegalArgumentException.class, () -> tool.execute("{\"pattern\":\"\"}"));
    }

    // 测什么：这个工具声明自己是只读的
    @Test
    void declaresItselfReadOnly() {
        assertTrue(new GlobTool(workspace).readOnly());
    }
}
