package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class MainTest {

    @Test
    void bannerReportsJava25() {
        assertTrue(Main.banner().endsWith("Java 25"));
    }

    @Test
    void parsesPrintPromptFlags() {
        assertNull(Main.parsePrintPrompt(null));
        assertNull(Main.parsePrintPrompt(new String[]{"--mode", "plan"}));
        assertEquals("读 pom.xml", Main.parsePrintPrompt(new String[]{"--print", "读 pom.xml"}));
        assertEquals("总结项目", Main.parsePrintPrompt(new String[]{"--mode", "default", "-p", "总结项目"}));
        assertEquals("", Main.parsePrintPrompt(new String[]{"--print"}));
    }
}
