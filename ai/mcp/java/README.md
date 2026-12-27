# Model Context Protocol in Java

Author: Animesh Kumar Dubey

MCP lets an AI application (the **host**, through an MCP **client**) use tools, resources and
prompts that a separate **server** provides, over JSON-RPC 2.0 on stdio or Streamable HTTP. This
section builds one example domain, a small **library catalogue** (books with id, title, author,
year, available; tools `search_books` and `reserve_book`; resource `catalogue://books/{id}`;
prompt `summarise_book`), twice:

* `mcp-sdk/`: the six shared lessons with the official MCP Java SDK and no framework.
* `spring-ai-mcp/`: the same catalogue as a Spring AI MCP server (`@McpTool`, `@McpResource`,
  `@McpPrompt`) and a Spring AI MCP client feeding the tools into `ChatClient`.

Everything runs offline: no API keys, no model provider. Models are deterministic stand-ins in
`fakes`/`fake` packages, clearly labelled. Servers listen on 127.0.0.1 only.

## Lessons

| Lesson | What it teaches | Tests |
|---|---|---|
| [01-first-server](mcp-sdk/src/main/java/com/tutorials/mcp/lesson01_firstserver/README.md) | Tools, resources, templates and prompts with `McpServer.sync`; strict schemas; the raw JSON-RPC handshake; the three error channels | `FirstServerTest`, `ContractGoldenTest`, `DemoOutputGoldenTest` |
| [02-client](mcp-sdk/src/main/java/com/tutorials/mcp/lesson02_client/README.md) | Client lifecycle, pagination, typed results from `structuredContent`, tool errors vs schema validation vs `McpError` | `ClientAndTransportTest`, `DemoOutputGoldenTest` |
| [03-transports](mcp-sdk/src/main/java/com/tutorials/mcp/lesson03_transports/README.md) | stdio with a child JVM; Streamable HTTP on embedded Tomcat; sessions, `DELETE`, `Origin` and `Host` checks, two SDK pitfalls | `StdioTransportTest`, `HttpTransportTest`, `KnownPitfallsTest` |
| [04-advanced-features](mcp-sdk/src/main/java/com/tutorials/mcp/lesson04_advancedfeatures/README.md) | Sampling with a deterministic client handler, elicitation (accept, decline, cancel), progress, logging levels | `AdvancedFeaturesTest`, `HttpTransportTest`, `DemoOutputGoldenTest` |
| [05-security](mcp-sdk/src/main/java/com/tutorials/mcp/lesson05_security/README.md) | Bearer tokens on HTTP, Origin/Host checks, per-client scopes, input guards, tool poisoning scanner, tool pinning against rug pulls | `SecurityTest`, `SecurityHttpTest`, `KnownPitfallsTest` |
| [06-mcp-with-agent](mcp-sdk/src/main/java/com/tutorials/mcp/lesson06_mcpwithagent/README.md) | A minimal agent loop over MCP tools: errors as observations, approval of writes, step budget | `AgentLoopTest`, `StdioTransportTest`, `DemoOutputGoldenTest` |
| [spring-ai-mcp](spring-ai-mcp/README.md) | The catalogue with Spring AI 2.1: annotated server, MCP client tools in `ChatClient`, read-only tool filter, framework gotchas | `CatalogueMcpToolsTest`, `FakeLibrarianChatModelTest`, `SpringMcpEndToEndTest`, `SpringContractGoldenTest`, `SpringDemoGoldenTest` |

Test counts: `mcp-sdk` 29 unit, 10 integration, 31 regression (7 of them in `NamedBugsTest`, one per
mistake these lessons once had); `spring-ai-mcp` 8 unit, 6 integration, 5 regression.

## Versions

| Component | Version | Used in |
|---|---|---|
| Java | 21 (`.java-version`) | both |
| Maven | 3.9 | both |
| MCP Java SDK (`io.modelcontextprotocol.sdk:mcp`) | 2.2.1 | `mcp-sdk` |
| MCP Java SDK, as managed by Spring AI | 2.2.0 | `spring-ai-mcp` |
| Tomcat embed core (hosts the SDK's servlet transport) | 11.0.30 | `mcp-sdk` |
| Jackson | 3.1 (`tools.jackson`, pulled in by the SDK) | both |
| Spring Boot | 4.2.0 | `spring-ai-mcp` |
| Spring AI (BOM) | 2.1.0 | `spring-ai-mcp` |
| JUnit | 5.14.5 (`mcp-sdk`), Jupiter 6.1 managed by Boot (`spring-ai-mcp`) | tests |
| AssertJ | 3.27.7 | tests |

MCP protocol version on the wire: 2025-11-25. The SDK also ships `io.modelcontextprotocol.modern`
for protocol 2026-07-28 (stateless, no `initialize`, sampling and logging deprecated by SEP-2577);
lesson 04 explains what that changes.

## Run

```bash
make test        # both projects: unit, integration, regression
make run-all     # every demo of both projects
make -C mcp-sdk run DEMO=lesson05_security.SecurityDemo
```

Each project also has `test-unit`, `test-integration`, `test-regression`, `golden` (rewrite the
golden files after an intended change, then review the diff) and `clean`.

## Gotchas found while writing this section

* SDK 2.2.1's HTTP session sweeper is a non-daemon thread that `closeGracefully` never stops: the
  JVM hangs on exit unless you set `sessionSweepInterval(null)` (lesson 03).
* Sync handlers on the servlet transport should run with `immediateExecution(true)`, or Tomcat
  occasionally truncates error responses (lesson 03; Spring AI sets it for you).
* A `tools/list` filter does not stop a hidden tool from running (lesson 05).
* Notifications reach a sync client out of order and after the call returns (lesson 04).
* Spring AI's MCP client hands the model `content` only, never `structuredContent`; generated
  schemas take names from Java parameters and are loose (`spring-ai-mcp`).
