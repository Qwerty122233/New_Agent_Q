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

## Plan: summary as a ledger record (L2 redesign, modeled on pi / opencode / Claude Code)

Summarizing on every turn is wasteful; mainstream agents compact once when a token threshold is crossed and persist the result. Design:

- The ledger gets a 4th record, `Message.Summary(text, keepLast)`, appended at the moment of compaction. `keepLast` = how many messages right before it are kept verbatim (relative count on purpose: `SessionStore.load` skips corrupt lines, so absolute indexes would drift).
- Projection (what the model sees) = latest Summary as a User message + the last `keepLast` messages before it + everything after it. The ledger itself is never edited.
- Trigger: estimated tokens (chars / 4) of the projection exceed a threshold. Cut point is chosen by a recent-token budget, aligned to a User boundary, never splitting a tool_call/tool_result pair.
- Later compactions send the previous summary plus the new messages with an update prompt (preserve old info, add new progress). Failure never crashes the loop: skip and carry on.
- L1 (tool-result truncation) keeps running every turn; it is cheap.
- Known simplifications: a single round larger than the budget cannot be split (compaction is skipped); no circuit breaker for repeated summary failures; no file-operation tracking.

Steps: 1 Summary record + SessionStore, 2 pure project(), 3 token estimate, 4 cut selection, 5 summarizer prompts, 6 wire into AgentLoop, 7 resume check, 8 Main wiring + remove the old per-turn L2 from `Compactor`.

## Conventions

- The loop must not depend on any provider, UI or persistence class; it sees only interfaces.
- Tools declare risk (read-only, destructive); whether a call is allowed is decided outside the tool.
- API keys come from the `AGENT_API_KEY` environment variable or `.env` (git-ignored). Never commit them.
- The older Spring attempt at `D:\wudao-harness-java` on this machine is reference only; do not copy its loop or compaction.

## User preferences

- The user's name is 费尔明 (Fermín); address them by it.
- The user dislikes high-oil, high-salt food; when suggesting recipes or meals, default to light, low-oil, low-salt options.

## Feature design references

- When designing new features, reference the implementations of pi (pi-mono), opencode, and Claude Code first; prefer their proven designs over inventing our own.
