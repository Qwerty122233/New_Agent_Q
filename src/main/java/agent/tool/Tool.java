package agent.tool;

import agent.core.ToolSpec;

public interface Tool {

    ToolSpec spec();

    String execute(String argumentsJson) throws Exception;

    default boolean readOnly()    { return false; }
    default boolean destructive() { return false; } //只有明确会删会覆盖的工具  才能标true
    //         默认值取"最保守"的一边：忘了声明的工具，不会被当成只读
}
