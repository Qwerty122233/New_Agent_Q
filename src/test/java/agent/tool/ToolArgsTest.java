package agent.tool;

import agent.core.ToolSpec;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

// ToolArgs 单元测试。
class ToolArgsTest {

    @Test
    void detectsTruncatedJson() {
        assertTrue(ToolArgs.jsonLooksTruncated("{\"path\":\"a.java"));
        assertTrue(ToolArgs.jsonLooksTruncated("{\"a\":[1,2"));
        assertTrue(ToolArgs.jsonLooksTruncated("{\"content\":\"hello\\\""));
        assertFalse(ToolArgs.jsonLooksTruncated("{\"path\":\"a.java\"}"));
        assertFalse(ToolArgs.jsonLooksTruncated("{\"a\":1,}"));
        assertFalse(ToolArgs.jsonLooksTruncated("not json"));
        assertFalse(ToolArgs.jsonLooksTruncated(""));
        assertFalse(ToolArgs.jsonLooksTruncated(null));
    }

    @Test
    void suggestsClosestToolName() {
        List<String> tools = List.of("read_file", "write_file", "edit", "glob", "grep", "shell");
        assertEquals(" — did you mean \"read_file\"?", ToolArgs.didYouMean("readFile", tools));
        assertEquals(" — did you mean \"glob\" or \"grep\"?", ToolArgs.didYouMean("glop", tools));
        assertEquals("", ToolArgs.didYouMean("totally_unrelated_xyz", tools));
        assertEquals("", ToolArgs.didYouMean("read_file", tools));
    }

    @Test
    void validatesRequiredFieldsAndTypes() {
        ToolSpec readFile = new ToolSpec(
                "read_file",
                "read a file",
                """
                {"type":"object","properties":{"path":{"type":"string"}},"required":["path"]}
                """
        );
        assertNull(ToolArgs.validate(readFile, "{\"path\":\"a.java\"}"));
        assertTrue(ToolArgs.validate(readFile, "{}").contains("path"));
        assertTrue(ToolArgs.validate(readFile, "{\"path\":123}").contains("string"));
        assertTrue(ToolArgs.validate(readFile, "[]").contains("object"));
        assertTrue(ToolArgs.validate(readFile, "{\"path\":\"a.java").contains("truncated"));
        assertTrue(ToolArgs.validate(readFile, "{\"path\":1,}").contains("invalid JSON"));

        // 空 schema 宽松放行（兼容测试里的假工具 echo）
        ToolSpec echo = new ToolSpec("echo", "echo", "{}");
        assertNull(ToolArgs.validate(echo, "{\"anything\":123}"));
    }
}
