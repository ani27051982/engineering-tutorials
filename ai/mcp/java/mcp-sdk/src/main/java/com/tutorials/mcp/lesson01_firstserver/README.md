# 01-first-server

Author: Animesh Kumar Dubey

## What

A complete MCP server for the library catalogue, built with the plain MCP Java SDK
(`io.modelcontextprotocol.sdk:mcp` 2.2.1): two tools (`search_books`, `reserve_book`), a static
resource (`catalogue://books`), a resource template (`catalogue://books/{id}`) and a prompt
(`summarise_book`). The demo talks to it with raw JSON-RPC lines, so you see exactly what crosses
the wire.

## Why

Every framework (Spring AI, LangChain4j, the TypeScript SDK) generates these same messages. Once
you have read one `initialize`, `tools/list` and `tools/call` exchange, the rest of the stack stops
being magic, and you can debug any MCP integration with a log of the wire traffic.

## How the code works

| File | Role |
|---|---|
| `CatalogueServer.java` | Builds every specification and registers it with `McpServer.sync(transportProvider)`. `configure(...)` returns the builder so later lessons can add tools; `build(...)` finishes it. |
| `RawJsonRpcSession.java` | Runs the server on `StdioServerTransportProvider` over in-process pipes and lets you send one JSON line and read one response line. |
| `FirstServerDemo.java` | The scripted conversation: handshake, list, call, read, prompt, and an error. |

Design points worth copying:

* **Domain first.** `BookCatalogue` knows nothing about MCP. The server is a thin adapter.
* **Strict input schemas.** `additionalProperties: false`, `pattern`, `minLength`/`maximum`.
  The SDK validates arguments against the schema before your handler runs (`validateToolInputs`
  defaults to true), so a typo like `qeury` is rejected instead of silently ignored.
* **Two outputs for one result.** `search_books` returns a text block (for the model) and
  `structuredContent` matching its `outputSchema` (for programs).
* **Honest annotations.** `readOnlyHint`, `destructiveHint`, `idempotentHint`, `openWorldHint` are
  hints for the host's approval UI. They are claims, not guarantees (see lesson 05).
* **Three error channels.** A business failure is a tool result with `isError: true` (the model
  reads it and can recover). A missing resource is a JSON-RPC error (`-32002`, resource not found).
  A missing prompt argument is `-32602` (invalid params). Protocol 2026-07-28 changed the code for a
  missing resource to `-32602`, so a client that talks to both versions should accept either.

## Gotchas

* The SDK derives the `resources` capability from **static resources only**. A server with only
  resource templates must pass `ServerCapabilities` explicitly, or clients never ask for its
  templates. `CatalogueServer.capabilities()` does that; `KnownPitfallsTest` pins it.
* On stdio, **stdout is the protocol channel**. One stray `System.out.println` or a logger writing
  to the console corrupts the stream. Log to stderr.
* `notifications/initialized` has no response. A client that waits for one hangs.
* The `logging` capability and server-to-client logging are deprecated from protocol 2026-07-28
  (SEP-2577). Version 2025-11-25, used here, still has them; lesson 04 explains.
* Build schemas with `Map`s and `Tool.builder(name, inputSchema)`. `Tool.builder(name)` and the
  `JsonSchema` record are deprecated in SDK 2.2.

## Run

```bash
make run DEMO=lesson01_firstserver.FirstServerDemo
```

Tests: `FirstServerTest` (unit), `ContractGoldenTest` and `DemoOutputGoldenTest` (regression,
golden files `tools_base.json`, `surface.json`, `tool_outputs.json`, `lesson01_transcript.txt`).
