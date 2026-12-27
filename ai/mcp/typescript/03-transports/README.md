# 03: Transports (stdio and Streamable HTTP)

Author: Animesh Kumar Dubey

**What.** The lesson-01 server served two ways, with the same client code on top:

- **stdio**: the client spawns the server as a child process and exchanges newline-delimited
  JSON-RPC over its stdin and stdout (`stdio-server.ts`, `connect.ts`).
- **Streamable HTTP**: one endpoint, `/mcp`, on `127.0.0.1` and a free port. POST carries client
  messages and is answered with JSON or an SSE stream; GET opens a server-to-client SSE stream;
  DELETE ends a session (`http-server.ts`). It runs **stateful** (sessions) or **stateless**.

**Why it matters.** stdio is how desktop hosts run local servers: no network, no auth, one client
per process. HTTP is how you run a shared remote server, and the session choice decides how you
scale it.

| | stateful | stateless |
|---|---|---|
| Session id | `Mcp-Session-Id` header, UUID | none |
| Server instances | one per session | one per POST |
| Server to client notifications later | yes, over the GET stream | no |
| Sampling and elicitation | yes | no |
| Horizontal scaling | needs sticky routing or a shared session store | any replica answers any request |
| State | in the session (or your database) | only in your database |

## How the code works

- `stdioParams()` starts the script with the same `node` binary and the tsx loader as a file URL,
  so it works from any working directory. `connectStdio()` collects the child's stderr.
- `serveStdio()` redirects `console.log` to stderr before connecting, and exits when stdin closes.
- `startHttpServer()` uses the SDK's `createMcpExpressApp()` (JSON body parser and, on localhost,
  Host-header validation against DNS rebinding) and `StreamableHTTPServerTransport`.
  - `localOriginOnly` answers 403 to a foreign `Origin` header. The specification says servers MUST
    validate it, and the SDK helper checks `Host` only.
  - Stateful: a new transport per `initialize`; the session is registered in
    `onsessioninitialized` (before the response is written, so a fast follow-up never races it) and
    removed in `onclose`. Unknown session ids get 404 so the client re-initializes.
  - Stateless: `sessionIdGenerator: undefined`, a fresh `McpServer` and transport per POST, both
    closed when the response closes. GET and DELETE answer 405.
  - `jsonResponse: true` answers POSTs with one JSON body instead of SSE.
- `connectHttp()` closes properly: `terminateSession()` (DELETE) and then `client.close()`.

## Gotchas

- **stdout is the protocol.** One `console.log` in a stdio server corrupts the stream. Pinned by a
  regression test with a deliberately noisy server.
- **The child does not inherit your environment.** The SDK passes only HOME, LOGNAME, PATH, SHELL,
  TERM and USER plus what you put in `env`. Good for secrets, surprising for `NODE_OPTIONS` or proxies.
- **`client.close()` does not end an HTTP session.** Without `terminateSession()` the server keeps
  it until its own timeout; count `openSessions()` and you will see the leak.
- **Bind to 127.0.0.1, not 0.0.0.0,** for local servers. `createMcpExpressApp()` only adds Host
  validation for localhost hosts; on `0.0.0.0` it just warns.
- **`http.close()` waits for open SSE streams.** `closeAllConnections()` first, or shutdown hangs.
- **Stateless servers cannot call back.** Sampling and elicitation do not work: each POST gets a new
  server that never saw `initialize`, so it does not know the client's capabilities, and the client's
  answer would arrive at yet another server. Log messages sent outside a request are dropped.
- The demo shares one catalogue across stateful sessions (as a database would) and gives each
  stateless request a fresh one, to make the "where does state live" question visible.

## Run it

```bash
npx tsx 03-transports/demo.ts    # or: make run LESSON=03-transports
```

Tests: `tests/unit/03-transports.test.ts`, `tests/integration/stdio.test.ts`,
`tests/integration/http.test.ts`, golden `demo-03-transports.json`.
