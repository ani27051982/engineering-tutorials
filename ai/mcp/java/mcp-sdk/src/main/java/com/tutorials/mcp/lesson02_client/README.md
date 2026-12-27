# 02-client

Author: Animesh Kumar Dubey

## What

An MCP client with `McpClient.sync(transport)`: the lifecycle (`initialize`, discovery, calls,
`closeGracefully`), a typed facade (`CatalogueClient`) that turns MCP results into `Book` records,
and the three ways a call can fail.

## Why

Hosts (an IDE, a chat app, your own agent) are MCP clients. Knowing what the client negotiates and
how errors surface decides whether your agent recovers from a bad call or crashes on it.

## How the code works

| File | Role |
|---|---|
| `ClientDemo.java` | Connects a client to the lesson 01 server over `InMemoryTransport` (in this module's `support` package): every message is serialised to JSON and parsed back, like a real transport, and logged. |
| `CatalogueClient.java` | Typed calls. `allTools` follows `nextCursor` (lists are paginated) for at most 100 pages; `searchBooks` reads `structuredContent`; `reserve` turns `isError` into an exception; `book` reads the resource template. |

The demo prints discovery, typed calls and then:

```
-- failure 1: tool error (isError=true, a normal result the model can read)
tool error: Dune is not available right now
-- failure 2: input rejected by the server's JSON Schema validation, before the handler
isError=true: Tool (reserve_book) input validation failed: ... /book_id: does not match the regex pattern ^B[0-9]{3}$
-- failure 3: protocol error (McpError), e.g. an unknown tool
McpError -32602: Unknown tool: invalid_tool_name
```

## Gotchas

* Capabilities are **derived from the handlers you register** on the builder (`sampling(...)`,
  `elicitation(...)`). A client without a sampling handler does not advertise sampling, and a
  well-behaved server will not ask.
* Schema validation failures come back as a **tool result** with `isError: true`, not as an
  exception. Protocol problems (unknown tool, malformed request) throw `McpError`.
* A request timeout is **not** an `McpError`: the SDK throws a runtime exception whose cause is a
  `java.util.concurrent.TimeoutException`. The server may still have done the work, so look before
  you repeat a write.
* The SDK's unknown-tool error literally says `Unknown tool: invalid_tool_name` whatever the name;
  the real name is in the error's `data`.
* Always call `closeGracefully()`. On stdio it ends the child process; on HTTP it sends `DELETE`
  to end the session.
* `GetPromptRequest` and `ReadResourceRequest` constructors are deprecated: use their builders.

## Run

```bash
make run DEMO=lesson02_client.ClientDemo
```

Tests: `ClientAndTransportTest` (unit), `DemoOutputGoldenTest.lesson02Client` (regression).
