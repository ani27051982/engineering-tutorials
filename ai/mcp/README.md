# Model Context Protocol (MCP) in Python, TypeScript and Java

Author: Animesh Kumar Dubey

The same six lessons in three languages, each on its official SDK. Every folder builds the same
small **library catalogue** server: books with `id`, `title`, `author`, `year` and `available`,
the tools `search_books` and `reserve_book`, the resource `catalogue://books/{id}` and the prompt
`summarise_book`. Read a lesson in one language, then open the folder with the same name in
another to compare.

Each language keeps its own list of six sample books (ids `b1`, `bk-001` and `B001`), so book ids
and some outputs differ between folders while the tools, resources, prompts and lessons are the same.

| Lesson | What it teaches | [Python](python/README.md) | [TypeScript](typescript/README.md) | [Java](java/README.md) |
|---|---|---|---|---|
| 01-first-server | Tools with input and output schemas, static and templated resources, prompts, tool errors versus protocol errors | `01-first-server/` | `01-first-server/` | `lesson01_firstserver` |
| 02-client | Connecting, listing with pagination, calling tools, reading resources, getting prompts, telling error kinds apart | `02-client/` | `02-client/` | `lesson02_client` |
| 03-transports | stdio with a child process, Streamable HTTP on a local port, sessions and stateless mode | `03-transports/` | `03-transports/` | `lesson03_transports` |
| 04-advanced-features | Sampling, elicitation, progress, cancellation, logging | `04-advanced-features/` | `04-advanced-features/` | `lesson04_advancedfeatures` |
| 05-security | Bearer tokens with a local fake verifier, audience and scope checks, input validation, tool poisoning | `05-security/` | `05-security/` | `lesson05_security` |
| 06-mcp-with-agent | An agent that finds the server's tools over MCP and calls them | LangGraph + langchain-mcp-adapters | hand-written agent loop | hand-written agent loop |

Java also has [`java/spring-ai-mcp`](java/spring-ai-mcp): the same catalogue as a Spring AI MCP
server (`@McpTool`, `@McpResource`, `@McpPrompt`) and a Spring AI MCP client feeding those tools to
`ChatClient`.

## Versions

| Folder | SDK |
|---|---|
| python | `mcp` 2.3.0 (lesson 06's agent runs in a second environment on `mcp` 1.30.0, because `langchain-mcp-adapters` 0.3.2 does not support 2.x yet) |
| typescript | `@modelcontextprotocol/sdk` 1.32.3, Node 22 |
| java/mcp-sdk | MCP Java SDK 2.2.1, Java 21 |
| java/spring-ai-mcp | Spring AI 2.1.0 on Spring Boot 4.2.0 (MCP Java SDK 2.2.0) |

Protocol versions: Python speaks 2026-07-28 and 2025-11-25, TypeScript and Java 2025-11-25. The newer
version has no sessions and no `initialize`, and it deprecates sampling and logging (lesson 04).

Every test runs offline. Unit tests use in-memory transports; integration tests start real
stdio child processes and real local HTTP servers on free ports. Each folder's README notes the
SDK bugs it works around, each pinned by a regression test.
