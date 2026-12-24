package agent.tool;

import agent.core.ToolSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

// 统一工具参数校验与纠错提示（参考 wudao core/src/tools/tool.ts）
// 零副作用纯函数类：不依赖模型、不执行工具、只做字符串和 JSON 校验。
public final class ToolArgs {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int SUGGEST_MAX_DISTANCE = 2;
    private static final int MAX_SUGGESTIONS = 2;

    private ToolArgs() {
    }

    // 检测 raw 是否看起来像"被输出上限截断的半截 JSON"（参考 wudao tools/tool.ts）。
    // 只有出现过结构字符（引号 / '{' / '['）且结尾仍有未闭合的字符串或括号，才判定为截断。
    // {"a": 1,} 闭合完整但语法错 → false；{"path": "a.java → true。
    public static boolean jsonLooksTruncated(String raw) {
        if (raw == null || raw.isEmpty()) {
            return false;
        }
        boolean inString = false;
        boolean escaped = false;
        boolean sawStructure = false;
        Deque<Character> stack = new ArrayDeque<>();
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (ch == '\\') {
                    escaped = true;
                } else if (ch == '"') {
                    inString = false;
                }
                continue;
            }
            if (ch == '"') {
                inString = true;
                sawStructure = true;
            } else if (ch == '{' || ch == '[') {
                stack.push(ch);
                sawStructure = true;
            } else if (ch == '}' || ch == ']') {
                if (!stack.isEmpty()) {
                    stack.pop();
                }
            }
        }
        return sawStructure && (inString || !stack.isEmpty());
    }

    // 模型拼错工具名时，给出最接近的候选提示（如： — did you mean "read_file"?）。
    // 使用 Levenshtein 编辑距离筛选距离 <= SUGGEST_MAX_DISTANCE 的候选；无匹配返回空串。
    public static String didYouMean(String name, Collection<String> known) {
        if (name == null || known == null || known.isEmpty()) {
            return "";
        }
        record Candidate(String name, int distance) {
        }
        List<Candidate> matches = new ArrayList<>();
        for (String candidate : known) {
            if (candidate == null || candidate.equals(name)) {
                continue;
            }
            int d = editDistance(name, candidate);
            if (d <= SUGGEST_MAX_DISTANCE) {
                matches.add(new Candidate(candidate, d));
            }
        }
        if (matches.isEmpty()) {
            return "";
        }
        matches.sort(Comparator.comparingInt(Candidate::distance).thenComparing(Candidate::name));
        List<String> top = matches.stream()
                .limit(MAX_SUGGESTIONS)
                .map(c -> "\"" + c.name() + "\"")
                .toList();
        return " — did you mean " + String.join(" or ", top) + "?";
    }

    // Levenshtein 编辑距离：长度差超过阈值时直接提前退出，避免无谓计算。
    private static int editDistance(String a, String b) {
        if (Math.abs(a.length() - b.length()) > SUGGEST_MAX_DISTANCE) {
            return SUGGEST_MAX_DISTANCE + 1;
        }
        int[] prev = new int[b.length() + 1];
        int[] curr = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            curr[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                int delete = prev[j] + 1;
                int insert = curr[j - 1] + 1;
                int replace = prev[j - 1] + cost;
                curr[j] = Math.min(Math.min(delete, insert), replace);
            }
            int[] tmp = prev;
            prev = curr;
            curr = tmp;
        }
        return prev[b.length()];
    }

    // 校验一次工具调用的 argumentsJson 是否符合 ToolSpec.parametersSchema。
    // 返回 null 表示通过；返回非空字符串表示清晰的错误原因（给模型看的）。
    public static String validate(ToolSpec spec, String argumentsJson) {
        String raw = argumentsJson == null ? "" : argumentsJson;
        JsonNode args;
        try {
            args = JSON.readTree(raw);
        } catch (Exception e) {
            if (jsonLooksTruncated(raw)) {
                return "arguments JSON appears truncated (unclosed string or bracket); split or retry with shorter arguments";
            }
            return "invalid JSON arguments: " + e.getMessage();
        }
        if (args == null || !args.isObject()) {
            return "arguments must be a JSON object";
        }
        if (spec == null || spec.parametersSchema() == null || spec.parametersSchema().isBlank()) {
            return null;
        }
        JsonNode schema;
        try {
            schema = JSON.readTree(spec.parametersSchema());
        } catch (Exception e) {
            // schema 本身坏了不怪模型，直接放行给工具自己处理
            return null;
        }
        if (!schema.isObject() || schema.isEmpty()) {
            return null;
        }
        // 1) 检查必填字段
        JsonNode required = schema.path("required");
        if (required.isArray()) {
            for (JsonNode req : required) {
                String key = req.asText();
                if (!args.has(key)) {
                    return "missing required argument: " + key;
                }
            }
        }
        // 2) 检查已提供字段的基础类型
        JsonNode properties = schema.path("properties");
        if (properties.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = args.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                String key = entry.getKey();
                JsonNode prop = properties.path(key);
                if (!prop.isObject()) {
                    continue;
                }
                String expectedType = prop.path("type").asText("");
                if (!expectedType.isEmpty() && !matchesType(entry.getValue(), expectedType)) {
                    return "argument '" + key + "' must be " + expectedType + ", got " + actualType(entry.getValue());
                }
            }
        }
        return null;
    }

    private static boolean matchesType(JsonNode value, String expected) {
        return switch (expected) {
            case "string" -> value.isTextual();
            case "number" -> value.isNumber();
            case "integer" -> value.isIntegralNumber();
            case "boolean" -> value.isBoolean();
            case "array" -> value.isArray();
            case "object" -> value.isObject();
            default -> true;
        };
    }

    private static String actualType(JsonNode value) {
        if (value == null || value.isNull()) return "null";
        if (value.isTextual()) return "string";
        if (value.isNumber()) return "number";
        if (value.isBoolean()) return "boolean";
        if (value.isArray()) return "array";
        if (value.isObject()) return "object";
        return value.getNodeType().name().toLowerCase();
    }
}
