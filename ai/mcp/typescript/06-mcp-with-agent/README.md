# 06: MCP with a hand-written agent loop

Author: Animesh Kumar Dubey

**What.** A minimal agent, about 80 lines, that discovers tools from an MCP server and lets a model
call them until it answers. No LLM framework: the model is anything with
`next(messages, tools) => tool_call | final`, and here it is a deterministic stand-in.

**Why it matters.** Frameworks hide the loop, and the loop is where agents fail: invented tools,
endless retries, errors that crash the run instead of informing the model, and permissions that
live only in the prompt. Seeing it bare makes those decisions explicit.

## How the code works

1. `discoverTools()` lists every tool (following cursors) and `toToolSpec()` turns each into what
   a provider's tool-calling API expects: name, description, JSON Schema. MCP already speaks JSON
   Schema, so no conversion is needed.
2. `runAgent()` starts the transcript with the user's task and asks the model for a turn.
3. For a `tool_call` it checks, in order: does the tool exist (models invent names), does the
   `allowTool` policy accept it (for example only `readOnlyHint` tools without a human), then calls
   it over MCP with a timeout.
4. The result goes back as a `tool` message: `structuredContent` as JSON when present, otherwise the
   text. Tool errors, protocol errors and timeouts are all fed back with `isError: true`, so the
   model decides what to do next; the loop never throws on them.
5. It stops on a `final` turn or after `maxSteps`.

`fake-model.ts` (stand-ins): `FakeLibrarianModel` understands "find a book by X [and reserve it]",
calls only tools it was shown, and reacts to results and errors. `LoopingModel` and
`HallucinatingModel` exercise the step budget and unknown-tool paths.

To use a real model, implement `ChatModel.next()` with your provider's tool-calling API: map
`ToolSpec` to its tool definition, `tool` messages to its tool-result message, and its tool-use
block to a `tool_call` turn. The loop does not change.

## Gotchas

- **Least privilege beats prompting.** With a reader token (lesson 05) the agent cannot reserve,
  because the tool is never offered. A system prompt saying "do not reserve" would not hold.
- **Always bound the loop** (`maxSteps`) and each tool call (`toolTimeoutMs`). A timeout does not say
  that the tool failed: the text tells the model to check before it repeats a write.
- **Feed errors back, do not throw.** A model that sees "ALREADY_RESERVED" can choose another book.
- **Tool results are untrusted input to the model.** A poisoned result can carry instructions
  (lesson 05); keep side-effecting tools behind a policy or a human.
- **Rediscover tools on `notifications/tools/list_changed`** in a long-running agent, and re-verify
  pins when you do.

## Run it

```bash
npx tsx 06-mcp-with-agent/demo.ts    # or: make run LESSON=06-mcp-with-agent
```

Tests: `tests/unit/06-agent.test.ts`, `tests/integration/agent.test.ts` (over stdio, stateless
HTTP and the secure server), golden `06-agent-transcript.json`, `demo-06-mcp-with-agent.json`.
