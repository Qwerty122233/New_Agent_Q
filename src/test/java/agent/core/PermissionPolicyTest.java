package agent.core;

import agent.tool.Tool;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

class PermissionPolicyTest {

    private static Tool fakeTool(String name, boolean readOnly, boolean destructive) {
        return new Tool() {
            public ToolSpec spec() {
                return new ToolSpec(name, "fake", "{}");
            }

            public String execute(String argumentsJson) {
                return "ok";
            }

            @Override
            public boolean readOnly() {
                return readOnly;
            }

            @Override
            public boolean destructive() {
                return destructive;
            }
        };
    }

    @Test
    void denyOverridesAllowAndAuto() {
        PermissionPolicy policy = new PermissionPolicy(
                PermissionMode.AUTO,
                Set.of("shell"),
                Set.of("shell"),
                Set.of("shell"));
        Tool shell = fakeTool("shell", false, true);
        PermissionDecision decision = policy.decide(shell, new ToolCall("c1", "shell", "{}"));
        assertInstanceOf(PermissionDecision.Deny.class, decision);
    }

    @Test
    void askOverridesAllowAndAuto() {
        PermissionPolicy policy = new PermissionPolicy(
                PermissionMode.AUTO,
                Set.of(),
                Set.of("shell"),
                Set.of("shell"));
        Tool shell = fakeTool("shell", false, true);
        PermissionDecision decision = policy.decide(shell, new ToolCall("c1", "shell", "{}"));
        assertInstanceOf(PermissionDecision.Ask.class, decision);
    }

    @Test
    void planModeAllowsOnlyReadOnlyTools() {
        PermissionPolicy policy = new PermissionPolicy(PermissionMode.PLAN, Set.of(), Set.of(), Set.of());
        Tool read = fakeTool("read_file", true, false);
        Tool write = fakeTool("write_file", false, true);
        assertInstanceOf(PermissionDecision.Allow.class,
                policy.decide(read, new ToolCall("c1", "read_file", "{}")));
        assertInstanceOf(PermissionDecision.Deny.class,
                policy.decide(write, new ToolCall("c2", "write_file", "{}")));
    }

    @Test
    void defaultModeIsFailClosedForUndeclaredTool() {
        PermissionPolicy policy = new PermissionPolicy(PermissionMode.DEFAULT, Set.of(), Set.of(), Set.of());
        Tool undeclared = fakeTool("mystery", false, false);
        PermissionDecision decision = policy.decide(undeclared, new ToolCall("c1", "mystery", "{}"));
        assertInstanceOf(PermissionDecision.Ask.class, decision);
    }

    @Test
    void denyRuleBlocksDangerousShellCommandEvenInAutoMode() {
        PermissionPolicy policy = new PermissionPolicy(
                PermissionMode.AUTO,
                Set.of(), Set.of(), Set.of(),
                PermissionPolicy.defaultDenyRules(),
                PermissionPolicy.defaultAskRules());
        Tool shell = fakeTool("shell", false, true);

        assertInstanceOf(PermissionDecision.Deny.class,
                policy.decide(shell, new ToolCall("c1", "shell", "{\"command\":\"rm -rf /\"}")));
        assertInstanceOf(PermissionDecision.Allow.class,
                policy.decide(shell, new ToolCall("c2", "shell", "{\"command\":\"mvn test\"}")));
    }

    @Test
    void askRuleGuardsCredentialFileEvenInAutoMode() {
        PermissionPolicy policy = new PermissionPolicy(
                PermissionMode.AUTO,
                Set.of(), Set.of(), Set.of(),
                PermissionPolicy.defaultDenyRules(),
                PermissionPolicy.defaultAskRules());
        Tool readFile = fakeTool("read_file", true, false);

        assertInstanceOf(PermissionDecision.Ask.class,
                policy.decide(readFile, new ToolCall("c1", "read_file", "{\"path\":\".env\"}")));
        assertInstanceOf(PermissionDecision.Allow.class,
                policy.decide(readFile, new ToolCall("c2", "read_file", "{\"path\":\"Main.java\"}")));
    }
}
