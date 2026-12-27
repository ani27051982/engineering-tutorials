# 06-mcp-with-agent

Author: Animesh Kumar Dubey

## What

A minimal agent loop: a model picks a tool, the loop calls it over MCP, the result goes back into
the conversation, until the model answers or a step budget runs out. The model is a deterministic
stand-in (`fakes/FakeLibrarianModel`, clearly labelled), so every run prints the same trace.

## Why

This is what every agent framework does under the hood. Writing it once shows where the
production decisions live: which tools the model sees, who approves writes, how errors reach the
model, and when to stop.

## How the code works

| File | Role |
|---|---|
| `AgentModel` | The model interface: `next(conversation, tools)` returns a `ToolCall` or a `FinalAnswer`. A real LLM adapter would implement it. |
| `McpToolBridge` | Turns `tools/list` into `ToolSpec`s (name, description, input schema, read-only hint) and executes calls. Every failure becomes a string starting `ERROR:` that the model can read: unknown tool, `isError` result, `McpError`, or no answer in time. |
| `AgentLoop` | The loop, with a step budget and an approval policy. `readOnlyOnly()` lets reads through and refuses writes (in a real host, a human approval prompt). The trace renders arguments in sorted order so it is reproducible. |
| `AgentDemo` | Search, reserve, on-loan refusal, the read-only policy, and a runaway model stopped by the budget. |

## Gotchas

* **Errors are observations, not exceptions.** If a failed call throws, the agent dies; if it
  becomes a tool result, the model can correct itself (search again, ask the user).
* Hallucinated tool names happen. Answer them like any other error, never by guessing.
* Always cap steps. A model that keeps calling tools burns tokens and, with write tools, does harm.
* Approve **writes**, not every call. The `readOnlyHint` comes from the server: trust it only for
  servers you trust (lesson 05).
* Keep the trace deterministic (sorted arguments). Map iteration order changes between JVM runs.

## Run

```bash
make run DEMO=lesson06_mcpwithagent.AgentDemo
```

Tests: `AgentLoopTest` (unit), `StdioTransportTest.theAgentLoopDrivesTheChildProcess`
(integration: the agent drives a server in a child JVM), `DemoOutputGoldenTest.lesson06Agent`
(regression).
