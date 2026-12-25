package agent.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkillLoaderTest {

    @Test
    void returnsEmptyWhenSkillsDirMissing(@TempDir Path dir) {
        assertTrue(SkillLoader.discover(dir).isEmpty());
        assertEquals("", SkillLoader.formatCatalog(List.of()));
    }

    @Test
    void parsesFrontmatterAndSortsByName(@TempDir Path dir) throws Exception {
        Path zeta = dir.resolve("skills/zeta");
        Path alpha = dir.resolve("skills/alpha");
        Files.createDirectories(zeta);
        Files.createDirectories(alpha);
        Files.writeString(zeta.resolve("SKILL.md"), """
                ---
                name: zeta
                description: Zeta workflow
                ---
                Body of zeta.
                """);
        Files.writeString(alpha.resolve("SKILL.md"), """
                ---
                name: alpha
                description: Alpha workflow
                ---
                Body of alpha.
                """);

        List<SkillLoader.SkillMeta> skills = SkillLoader.discover(dir);
        assertEquals(2, skills.size());
        assertEquals("alpha", skills.get(0).name());
        assertEquals("Alpha workflow", skills.get(0).description());
        assertEquals(alpha.resolve("SKILL.md"), skills.get(0).path());
        assertEquals("zeta", skills.get(1).name());

        String catalog = SkillLoader.formatCatalog(skills);
        assertTrue(catalog.contains("<available-skills>"));
        assertTrue(catalog.contains("- alpha: Alpha workflow"));
        assertTrue(catalog.contains("- zeta: Zeta workflow"));
        assertTrue(catalog.indexOf("alpha") < catalog.indexOf("zeta"));
    }

    @Test
    void fallsBackToDirNameWhenFrontmatterMissing(@TempDir Path dir) throws Exception {
        Path skillDir = dir.resolve("skills/my-skill");
        Files.createDirectories(skillDir);
        Files.writeString(skillDir.resolve("SKILL.md"), "# Just markdown body\n");

        List<SkillLoader.SkillMeta> skills = SkillLoader.discover(dir);
        assertEquals(1, skills.size());
        assertEquals("my-skill", skills.get(0).name());
        assertEquals("", skills.get(0).description());
    }
}
