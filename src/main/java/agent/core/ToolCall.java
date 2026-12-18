package agent.core;

public record ToolCall(String id, String name, String arguments) {
}

/**
 * 模型发起的一次工具调用，有id、name、arguments
 */