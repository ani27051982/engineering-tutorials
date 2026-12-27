# 08-agents-and-mcp

Author: Animesh Kumar Dubey

Code: `src/main/java/com/tutorials/langchain4j/lesson08_agentsmcp/`
MCP server: `tests/mcpserver/TinyMcpServer.java` (test sources, started as a child process)
Entry point: `AgentsAndMcpDemo` (needs `target/test-classes` on the classpath for the MCP part;
`make run-all` adds it)

## What it is

Two modules that are still **beta** in 1.25 (`1.25.0-beta35`):

- **`langchain4j-agentic`** builds multi-agent systems. An agent is an AI service method annotated
  with `@Agent`, or a plain Java function (`nonAiAgentBuilder`). Agents share an `AgenticScope`, a
  key-value state: each agent reads its inputs from the scope by name and writes its `outputKey`.
  Workflows compose agents: sequence, parallel, loop, conditional, and the **supervisor**, where a
  planner model chooses the next agent at each step.
- **`langchain4j-mcp`** is a Model Context Protocol **client**. `DefaultMcpClient` talks to a server
  over a transport (here stdio to a child process), and `McpToolProvider` turns the server's tools
  into tools any AI service or agent can call.

## Why it matters

A fixed sequence is predictable, cheap and easy to test; a supervisor is flexible and pays for it
in model calls and in failure modes (loops, wrong agent, made-up arguments). Knowing both lets you
use the planner only where the order really depends on the request. MCP is how tools are shared
across teams and languages: the shop's warehouse tools could be written in any language and still
plug into a LangChain4j service unchanged.

## How the code works

**Sequence** (`Workflows.blurbPipeline`): `priceLookup` (Java) writes `price`, `blurbWriter` (AI)
reads `product` and `price` and writes `blurb`, `blurbEditor` (AI) writes `finalBlurb`, which is the
sequence's output. Inputs come from `invoke(Map.of("product", "Aero Helmet"))`.

**Supervisor** (`Workflows.supportSupervisor`): sub-agents `orderLookup` and `currencyConverter`
(Java) and `replyWriter` (AI). For each step the supervisor sends its built-in planner prompt
("You are a planner expert ...") with one card per agent (name, description, arguments) and the last
response; the planner answers `{"agentName": ..., "arguments": {...}}`, and `"done"` ends the run.
`AgentsModel` plays the planner deterministically:

```
supervisor: Hi! Order A-1001 is SHIPPED, total 114.90 USD. That is 105.71 EUR. Thanks for riding with Spoke & Chain.
   ran orderLookup -> Order A-1001 is SHIPPED, total 114.90 USD.
   ran currencyConverter -> That is 105.71 EUR.
   ran replyWriter -> Hi! Order A-1001 is SHIPPED, ...
runaway:    Order A-1002 is PACKING, total 42.00 USD. (after 3 invocations, cap 3)
```

**MCP** (`McpBasics`): `StdioMcpTransport` starts `java -cp <classpath> mcpserver.TinyMcpServer`;
`DefaultMcpClient` pins `protocolVersion("2025-11-25")` and disables the background health check;
`McpToolProvider` exposes `stock_level` and `shipping_quote` (optionally filtered by name).
`TinyMcpServer` answers `initialize`, `ping`, `tools/list` and `tools/call` with newline-delimited
JSON-RPC and logs only to stderr. A line that is not JSON gets a parse error (`-32700`, `id` null)
and the server goes on: one broken message must not end the process for its client. The integration test also puts MCP tools inside an agentic
sequence (`McpStdioIntegrationTest.mcpToolsInsideAnAgenticSequence`).

## Gotchas

Agents (pinned in `regression/NamedRegressionTest` or `unit/AgentsTest`):

- **The agent name defaults to the method name.** Two interfaces with a `write` method are both
  "write" to the planner. Always set `@Agent(name = ...)`.
- **Names are the wiring.** `@V("price")` must equal another agent's `outputKey`; a typo is not a
  compile error, it is a missing input at run time.
- **`maxAgentsInvocations` stops silently.** A planner that never says "done" is cut off after the
  limit (default 10) and the supervisor returns the last response as if it had finished. Log
  `agenticScope().agentInvocations()` and alert when the count hits the limit.
- **Every supervisor step is a planner call,** plus the agent's own calls. The demo run costs 4
  planner calls and 1 writer call for 3 agents. The planner keeps its own chat memory (a 20 message
  window by default).
- **The response strategy decides what you get back:** `LAST` (default) is the last agent's output,
  `SUMMARY` the planner's recap, `SCORED` asks the model to pick between them (one more call).
- **Beta API.** Builder methods and package names in `langchain4j-agentic` and `langchain4j-mcp`
  have changed between betas. Pin the BOM and read the release notes on every upgrade.

MCP:

- **stdout is the protocol.** A server that prints a log line to stdout corrupts the stream. Log to
  stderr.
- **Pin the protocol version.** Without it the client first probes with the newer `server/discover`
  request and falls back to `initialize`, which costs a round trip and depends on how the server
  rejects an unknown method (it must answer with an error, `-32601`, not hang).
- **Two kinds of errors.** A result flagged `isError: true` ("Unknown SKU") is shown to the model as
  text; a JSON-RPC error ("Unknown tool") becomes an exception in the client.
- **The client owns a process.** Close it (`try-with-resources`), or the child outlives the request;
  the integration test checks the process count drops after `close()`.
- **Classpath under Surefire.** `java.class.path` in a forked test JVM can be a single manifest-only
  jar; `McpBasics.currentClasspath()` prefers `surefire.test.class.path` when it is set.
- **Tool lists are fetched from the server,** so a server change changes your prompt. Filter tools
  by name (`filterToolNames`) and pin the list in a test (`regression/GoldenArtifactsTest`).

## How to run

```bash
make run-all     # or, after one build:
java -cp "target/classes:target/test-classes:$(cat target/classpath.txt)" \
  com.tutorials.langchain4j.lesson08_agentsmcp.AgentsAndMcpDemo
mvn test -Dgroups=unit -Dtest='AgentsTest,TinyMcpServerTest'
mvn test -Dgroups=integration -Dtest=McpStdioIntegrationTest
```
