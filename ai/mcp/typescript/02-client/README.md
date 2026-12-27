# 02: An MCP client

Author: Animesh Kumar Dubey

**What.** `LibraryClient`, a thin typed wrapper over the SDK's `Client`: connect over any
transport, list every tool (following pagination), call tools, read resources, get prompts, and
classify failures.

**Why it matters.** Most MCP bugs in production are on the client side: reading only the first
page of `tools/list`, treating `isError` results as success, or retrying a request that can never
succeed. A client has to tell apart three kinds of failure because each needs a different reaction.

## How the code works

- `LibraryClient.connect(transport)` runs the `initialize` handshake: protocol version
  negotiation, capability exchange, server info and instructions (`client.getInstructions()`).
- `listAllTools()` follows `nextCursor` until the server stops sending one, with a page cap so a
  buggy server cannot loop forever. The test uses the low-level `Server` to serve a paged list.
- `call()` turns an `isError: true` result into a `ToolCallError`. `reserveBook()` then turns that
  into a value (`{ ok: false, reason }`) because "already reserved" is an expected outcome.
- `searchBooks()` parses `structuredContent` with zod. The SDK has already validated it against
  the tool's JSON Schema; the zod parse gives a static type and protects against servers that
  return structured data without declaring an `outputSchema`.
- `readBook()` maps both not-found codes (`-32002` and `-32602`, see lesson 01) to `undefined` and
  rethrows everything else.
- `classifyFailure()` sorts errors into:

| Kind | Example | What to do |
|---|---|---|
| `tool` | `isError: true` from the tool | show the text to the model or user; maybe retry with other input |
| `protocol` | `McpError -32602 Prompt nope not found` | fix the request; retrying will not help |
| `timeout` | `McpError -32001 Request timed out` (also aborts) | retry with backoff if the call is idempotent |
| `transport` | `McpError -32000` or "Not connected" | reconnect first |

## Gotchas

- **Default request timeout is 60 s.** Pass `{ timeout }` per call; for long tools that report
  progress, `resetTimeoutOnProgress: true` plus `maxTotalTimeout` is safer than a huge timeout.
- **A timeout or abort sends `notifications/cancelled`** to the server, but the server may already
  have done the work. Never assume a timed-out `reserve_book` did nothing.
- **Aborts surface as `McpError` with code `RequestTimeout` (-32001)**, carrying your abort reason
  in the message, not as a DOM `AbortError`.
- **`callTool` validates `structuredContent` only if it has seen the tool's `outputSchema`**, which
  it caches from `tools/list`. Call `listTools()` before relying on that validation.
- Results are typed loosely by the SDK (`content` is a union); narrow by `type` before reading text.

## Run it

```bash
npx tsx 02-client/demo.ts    # or: make run LESSON=02-client
```

Tests: `tests/unit/02-client.test.ts`, `tests/integration/stdio.test.ts` (the same client over a
child process), golden `demo-02-client.json`.
