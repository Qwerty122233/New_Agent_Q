# new-agent

A coding agent core in plain Java 25 (no Spring), built step by step.
Dependencies: Jackson, JUnit 5.

## Build and test

The system `JAVA_HOME` points at Java 17, so use `m.cmd`, which sets `JAVA_HOME=D:\jdk25` and calls the Maven Wrapper:

```
m.cmd test                # run tests
m.cmd -q package          # build
```

To run `agent.Main` use the IDE run button (it puts the Jackson jars on the classpath).
A bare `java -cp target\classes agent.Main` fails with NoClassDefFoundError for Jackson.
Usage: `Main <task description>`; it needs `AGENT_API_KEY` (env var or `.env`).

From Git Bash: `cmd //c "m.cmd test"`.

## Milestones

1. Model port, DeepSeek call, agent loop, `shell` + `read_file`
2. SSE streaming, `write_file` / `edit` / `grep` / `glob`, permission prompts
3. JSONL sessions, crash repair, resume
4. Compaction ladder, byte-stable request serialization, cache hit tracking

## Conventions

- The loop must not depend on any provider, UI or persistence class; it sees only interfaces.
- Tools declare risk (read-only, destructive); whether a call is allowed is decided outside the tool.
- API keys come from the `AGENT_API_KEY` environment variable or `.env` (git-ignored). Never commit them.
- The older Spring attempt at `D:\wudao-harness-java` on this machine is reference only; do not copy its loop or compaction.

## User preferences

- The user's name is 费尔明 (Fermín); address them by it.
- The user dislikes high-oil, high-salt food; when suggesting recipes or meals, default to light, low-oil, low-salt options.
