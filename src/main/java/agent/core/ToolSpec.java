package agent.core;
/**
给模型看的工具说明书 名称、描述、参数的JSON SChema
 只是数据 不含执行逻辑
 */
public record ToolSpec(String name, String description, String parametersSchema) {
}
