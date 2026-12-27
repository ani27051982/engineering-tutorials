# 03-transports

Author: Animesh Kumar Dubey

## What

The same server on the two standard transports:

* **stdio**: the client starts the server as a child JVM (`StdioClientTransport` +
  `ServerParameters`) and speaks newline-delimited JSON-RPC on its stdin and stdout.
* **Streamable HTTP**: the SDK's `HttpServletStreamableServerTransportProvider` is a plain
  servlet, hosted here by embedded Tomcat on `127.0.0.1` and a free port; the client uses
  `HttpClientStreamableHttpTransport` (JDK `HttpClient`, no extra dependency).

## Why

stdio is what desktop hosts use for local tools: no port, no auth, one client per process.
Streamable HTTP is what you deploy: many clients, sessions, load balancers, and therefore
authentication (lesson 05).

## How the code works

| File | Role |
|---|---|
| `StdioCatalogueServer.java` | `main` for the child process. Diagnostics go to **stderr**. |
| `ChildJvm.java` | Builds the child command from `java.home` and `java.class.path`, so the child runs the same code as the parent. |
| `StdioTransportDemo.java` | Starts the child, collects its stderr with `setStdErrorHandler`, calls tools, closes (which ends the process). |
| `HttpCatalogueServer.java` | Embedded Tomcat, servlet at `/mcp`, async support on, port 0, Origin and Host checks. |
| `HttpTransportDemo.java` | SDK client calls plus raw HTTP: `initialize` returns `Mcp-Session-Id`; a request without it gets `400`; `DELETE` ends the session. |

## Gotchas

* **The SDK's servlet transport checks no headers by default.** The specification says "Servers MUST
  validate the `Origin` header on all incoming connections to prevent DNS rebinding attacks", with
  HTTP 403 for a bad one. `transportBuilder()` sets the SDK's
  `DefaultServerTransportSecurityValidator` (`Origin` 403, `Host` 421).
* **The SDK 2.2.1 session sweeper never stops.** The servlet provider starts a non-daemon
  `Schedulers.newSingle` thread for idle-session sweeping, and `closeGracefully()` does not dispose
  it, so the JVM never exits. `HttpCatalogueServer.transportBuilder()` sets
  `sessionSweepInterval(null)`. Pinned by `KnownPitfallsTest`.
* **Run sync handlers on the servlet thread.** By default `McpServer.sync` moves handlers to
  Reactor's `boundedElastic` pool, so the response is written and the async context completed from
  another thread. On Tomcat 11 that race occasionally (about 1 in 150 calls whose handler throws)
  ends the chunked response early and the client gets `IOException: chunked transfer encoding`.
  `immediateExecution(true)` fixes it. Spring AI's auto-configuration sets the same flag for
  servlet apps. Pinned by `KnownPitfallsTest` (300 calls).
* A cold child JVM takes about a second: give `initializationTimeout` room, and reuse one child per
  test class.
* stdio servers must never print to stdout. The child's `-Dslf4j.provider=...NOP...` silences
  SLF4J's "no provider" notice, which would otherwise go to stderr on every start.
* HTTP sessions are bearer-like: anyone holding a session id can use it. Never treat the session id
  as authentication.

## Run

```bash
make run DEMO=lesson03_transports.StdioTransportDemo
make run DEMO=lesson03_transports.HttpTransportDemo
```

Tests: `StdioTransportTest`, `HttpTransportTest` (integration: real child process, real HTTP
server), `DemoOutputGoldenTest` (regression), `KnownPitfallsTest` (regression).
