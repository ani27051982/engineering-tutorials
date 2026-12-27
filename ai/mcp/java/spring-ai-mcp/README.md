# spring-ai-mcp: the catalogue with Spring AI MCP

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/ai--mcp-java-spring-ai-mcp.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/ai.yml)

Author: Animesh Kumar Dubey

## What

The same library catalogue as `mcp-sdk`, built the Spring way:

* **Server** (`server/`): a Spring Boot 4.2 app with `spring-ai-starter-mcp-server-webmvc`. The
  bean `CatalogueMcpTools` carries `@McpTool` (`search_books`, `reserve_book`), `@McpResource`
  (`catalogue://books/{id}`) and `@McpPrompt` (`summarise_book`). Spring AI scans it, generates
  the JSON schemas and serves Streamable HTTP at `/mcp`.
* **Client** (`client/`): a separate Boot context with `spring-ai-starter-mcp-client`. The starter
  connects at start-up and exposes the server's tools as a `SyncMcpToolCallbackProvider`;
  `LibraryAssistant` hands them to `ChatClient`, whose `ToolCallingAdvisor` runs the tool loop.
* **Model** (`fake/FakeLibrarianChatModel`): a deterministic stand-in `ChatModel`, clearly
  labelled, following the pattern of `spring/spring-ai/spring-ai-2`'s fake package. No API key.

## Why

In a Spring application you rarely touch `McpServer.sync(...)` or `McpClient.sync(...)`. You write
annotated methods and properties, and Spring AI does what `mcp-sdk` lessons 01 to 03 and 06 do by
hand. Knowing both shows what the annotations generate and where the framework's defaults bite.

## How the code works

* `@McpTool` vs `@Tool`: Spring AI 2.1 has both. `@McpTool` (package
  `org.springframework.ai.mcp.annotation`) is MCP-native: tool annotations (hints), titles,
  injectable `McpSyncRequestContext` for logging, progress, sampling and elicitation. `@Tool`
  methods exposed through a `ToolCallbackProvider` bean are also published by the server, but
  without MCP-specific metadata. This module uses `@McpTool`.
* `CatalogueServerApplication.start(port)` and `AssistantApplication.start(url, readOnly)` set all
  properties in code, so the demo and tests can run a server on a free port and point a client at
  it. Both starters share one classpath, so each side switches the other off
  (`spring.ai.mcp.client.enabled=false`, `spring.ai.mcp.server.enabled=false`).
* `library.assistant.read-only=true` adds an `McpToolFilter` bean: only tools the server marks
  read-only reach the model. The MCP client still sees all of them.

Demo excerpt (`make run-all`):

```
user: Reserve "Neuromancer" for M-7
  tool: search_books {"limit":1,"query":"Neuromancer"}
  tool: reserve_book {"book_id":"B004","member_id":"M-7"}
  assistant: Done. Reserved Neuromancer for member M-7 (reservation R-M-7-B004)
user: Reserve "Dune" for M-1234567
  tool: search_books {"limit":1,"query":"Dune"}
  tool: reserve_book {"book_id":"B001","member_id":"M-1234567"}
  assistant: That did not work: Error calling tool: [TextContent[annotations=null, text=member_id must look like M-1, meta=null]]
```

## Gotchas

* **`/mcp` accepts any `Origin` by default.** The MCP specification says servers MUST validate that
  header (403 for a foreign one). The `McpServerCustomizer` bean in `CatalogueServerApplication` sets
  the SDK's validator on the transport.
* **Argument names are Java parameter names.** `@McpToolParam` has no `name`, so the schema
  property is whatever the parameter is called (compile with `-parameters`). To keep the
  `book_id` wire contract the parameters are written in snake_case.
* **Generated schemas are loose.** No `pattern`, no `minLength`, no `additionalProperties: false`.
  Validate in the method; the `tools.json` golden shows exactly what is generated.
* **Resource URI variables bind by position**, not by name.
* **Structured-only results are invisible to Spring AI's own client.** `SyncMcpToolCallback`
  gives the model the JSON of `content` only (without the `type` field). With
  `generateOutputSchema = true` a tool returns `structuredContent` alone and the model sees `[]`.
  `search_books` builds its `CallToolResult` by hand with both. Pinned by a regression test.
* **Tool errors reach the model as a Java `toString`.** An `isError` result becomes a
  `ToolExecutionException` whose message (above) is what the model reads, and the callback logs it
  at ERROR. Keep error texts short and plain.
* **Graceful shutdown waits 30 s.** Boot shuts down gracefully by default, and a client's open
  `GET /mcp` SSE stream counts as an active request. The demo uses `server.shutdown=immediate`;
  production should keep graceful with a short `spring.lifecycle.timeout-per-shutdown-phase`.
* Spring AI 2.1.0 manages MCP SDK **2.2.0**; `mcp-sdk` uses 2.2.1. Do not override the version.
* `ChatClient.Builder.defaultToolCallbacks(...)` is deprecated for removal in 2.x; pass the
  provider to `defaultTools(...)`, which resolves its tools per request.
* Spring AI sets `immediateExecution(true)` for servlet apps, the fix `mcp-sdk` lesson 03 applies
  by hand.

## Run

```bash
make test
make run-all   # server and client on a free port, prints the transcript
make run       # the server alone on http://127.0.0.1:8080/mcp
```

Tests: `CatalogueMcpToolsTest`, `FakeLibrarianChatModelTest` (unit, no context);
`SpringMcpEndToEndTest` (integration: both contexts over real HTTP); `SpringContractGoldenTest`,
`SpringDemoGoldenTest` (regression, `tests/regression/golden/`).
