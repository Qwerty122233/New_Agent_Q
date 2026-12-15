package agent;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class MainTest {

    @Test
    void bannerReportsJava25() {
        assertTrue(Main.banner().endsWith("Java 25"));
    }
}
