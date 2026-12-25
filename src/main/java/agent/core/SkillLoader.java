package agent.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

// Skills 发现与目录渲染（参考 wudao ADR 0003 第 2 信任层级）。
// 渐进式披露：启动时只把 name + description + path 放进 systemPrompt，
// 正文不塞进去，模型需要时再自己调用 read_file 读取完整的 SKILL.md。

/**
 * 启动时扫一遍项目里的 skills/*'/'SKILL.md 把每个技能名字，一句话简介、文件路径读出来  排好序
 * 把这份清单排版成一小段文字，拼进systemPrompt  告诉模型
 */
public final class SkillLoader {

    static final String SKILLS_DIR = "skills";
    static final String SKILL_FILE = "SKILL.md";

    public record SkillMeta(String name, String description, Path path) {
    }

    private SkillLoader() {
    }

    // 扫描 root/skills/*/SKILL.md，解析可选 YAML frontmatter，按 name 排序保证前缀稳定。
    // 转换成统一格式的SkillMeta
    public static List<SkillMeta> discover(Path root) {
        if (root == null) {
            return List.of();
        }
        Path skillsDir = root.resolve(SKILLS_DIR);
        if (!Files.isDirectory(skillsDir)) {
            return List.of();
        }
        List<SkillMeta> found = new ArrayList<>();
        try (Stream<Path> entries = Files.list(skillsDir)) {
            for (Path entry : entries.toList()) {
                if (!Files.isDirectory(entry)) {
                    continue;
                }
                Path skillFile = entry.resolve(SKILL_FILE);
                if (!Files.isRegularFile(skillFile)) {
                    continue;
                }
                String content;
                try {
                    content = Files.readString(skillFile, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    continue;
                }
                found.add(parseSkillMeta(entry.getFileName().toString(), skillFile, content));
            }
        } catch (IOException e) {
            return List.of();
        }
        found.sort(Comparator.comparing(SkillMeta::name));
        return found;
    }

    private static SkillMeta parseSkillMeta(String fallbackName, Path skillFile, String content) {
        String name = fallbackName;
        String description = "";
        String[] lines = content.split("\\R");//按换行符把整段文本切成一行一行的字符串数组
        if (lines.length > 0 && lines[0].trim().equals("---")) {
            for (int i = 1; i < lines.length; i++) {
                String line = lines[i].trim();
                if (line.equals("---")) {
                    break;
                }
                int colon = line.indexOf(':');
                if (colon <= 0) {
                    continue;
                }
                String key = line.substring(0, colon).trim();
                String value = line.substring(colon + 1).trim();
                if ("name".equals(key) && !value.isEmpty()) {
                    name = value;
                } else if ("description".equals(key)) {
                    description = value;
                }
            }
        }
        return new SkillMeta(name, description, skillFile);
    }

    // 把发现的 SkillMeta 列表渲染成给模型看的精简目录；空列表返回 ""。
    public static String formatCatalog(List<SkillMeta> skills) {
        if (skills == null || skills.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("\n\n<available-skills>\n");
        sb.append("When a task matches a skill below, call read_file on its SKILL.md path first.\n");
        for (SkillMeta skill : skills) {
            sb.append("- ").append(skill.name());
            if (!skill.description().isEmpty()) {
                sb.append(": ").append(skill.description());
            }
            sb.append(" (read ").append(skill.path()).append(")\n");
        }
        sb.append("</available-skills>");
        return sb.toString();
    }
}
