package agent.tool;

import agent.core.ToolSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Locale;

// PersistentShellManager 的 Tool 适配器（框架版）：
// 对大模型暴露统一的 bg_shell 工具，通过 action=start|poll|stop|list 管理后台长任务。
public final class BgShellTool implements Tool {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final PersistentShellManager manager;

    public BgShellTool(PersistentShellManager manager) {
        this.manager = manager;
    }

    @Override
    public ToolSpec spec() {
        return new ToolSpec(
                "bg_shell",
                "Manage persistent background shell sessions (start, poll, stop, list).",
                """
                {"type":"object","properties":{
                  "action":{"type":"string","enum":["start","poll","stop","list"],"description":"lifecycle action"},
                  "command":{"type":"string","description":"command to run (required for start)"},
                  "id":{"type":"string","description":"session id (required for poll/stop)"}
                },"required":["action"]}
                """);
    }
    //这 4 个选项刚好覆盖了一条后台长命令从生到死的完整生命周期
    @Override
    public String execute(String argumentsJson) throws Exception {
        JsonNode args = JSON.readTree(argumentsJson);
        String action = args.path("action").asText("").trim().toLowerCase(Locale.ROOT);
        return switch (action) {
            case "start" -> format(manager.start(args.path("command").asText("")));
            case "poll" -> format(manager.poll(args.path("id").asText("")));
            case "stop" -> format(manager.stop(args.path("id").asText("")));
            case "list" -> formatList(manager.list());
            default -> throw new IllegalArgumentException("unsupported action: " + action + " (expected start|poll|stop|list)");
        };
    }

    @Override
    public boolean destructive() {
        return true;
    }


    //把快照对象格式化成一段简洁文本  作为工具返回值交给大模型
    //比如刚启动：   id=sh-a1b2c3d4e5f60708 status=RUNNING
    private static String format(PersistentShellManager.Snapshot s) {
        StringBuilder sb = new StringBuilder();
        sb.append("id=").append(s.id()).append(" status=").append(s.status());
        if (s.exitCode() != null) {
            sb.append(" exit=").append(s.exitCode());
        }
        if (s.output() != null && !s.output().isEmpty()) {
            sb.append('\n').append(s.output());
        }
        return sb.toString();
    }
    //把所有后台shell任务的快照列表拼出来
    //sh-a1b2c3d4e5f60708 [RUNNING] npm run dev
    //sh-9f8e7d6c5b4a3210 [EXITED] mvn test
    private static String formatList(List<PersistentShellManager.Snapshot> list) {
        if (list.isEmpty()) {
            return "(no background shell sessions)";
        }
        StringBuilder sb = new StringBuilder();
        for (PersistentShellManager.Snapshot s : list) {
            if (!sb.isEmpty()) {
                sb.append('\n');
            }
            sb.append(s.id()).append(" [").append(s.status()).append("] ").append(s.command());
        }
        return sb.toString();
    }
}
