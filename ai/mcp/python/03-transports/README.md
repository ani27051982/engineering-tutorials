# 03 Transports: stdio and Streamable HTTP

Author: Animesh Kumar Dubey

## What

The lesson 01 server over the two standard transports, and the same client code (`explore()`
from lesson 02) run against four setups, giving identical transcripts:

```
stdio                  protocol=2026-07-28  session ids=0  transcript=same
http-modern            protocol=2026-07-28  session ids=0  transcript=same
http-legacy            protocol=2025-11-25  session ids=1  transcript=same
http-legacy-stateless  protocol=2025-11-25  session ids=0  transcript=same
```

Files: `serve.py` (CLI server: `--transport stdio|http`), `http_harness.py` (run an ASGI app on a
free local port), `wire.py` (a raw modern request without the SDK), `demo.py`.

## Why

stdio is what desktop hosts use for local servers: the host spawns your process and speaks
JSON-RPC over its stdin and stdout. Streamable HTTP is for remote and shared servers. The choice
changes **process lifetime and state**: one stdio process per client, one HTTP process for many.

## How the code works

* stdio: `Client(StdioServerParameters(command, args, env))` spawns `python -m transports.serve`.
  The child does not inherit your environment (only `HOME`, `PATH` and a few more), so
  `server_command()` passes `PYTHONPATH` explicitly.
* HTTP: `server.streamable_http_app(stateless_http=..., json_response=...)` is a Starlette app
  mounted at `/mcp`. `serve_http_for()` binds port 0 first, so the OS picks a free port, then
  hands the socket to uvicorn: no guessed ports, no races, parallel test runs never collide.
* Protocol eras. **2026-07-28** (modern) is sessionless: every POST carries the version in the
  `MCP-Protocol-Version` header and in `params._meta`, plus an `Mcp-Method` header (and `Mcp-Name`
  for the tool, prompt or resource URI) so proxies can route without parsing JSON. **2025-11-25** (legacy) starts with `initialize`, and the server mints
  an `Mcp-Session-Id`. `stateless_http=True` only affects the legacy leg (no session kept).
* The client side of HTTP is configured on an `httpx2.AsyncClient`
  (`mcp.shared._httpx_utils.create_mcp_http_client(headers=...)`) passed to
  `streamable_http_client(url, http_client=...)`. In 2.x there is no `headers=` argument.

## Gotchas

* Never `print()` in a stdio server: stdout **is** the protocol. Log to stderr (regression test
  `test_stdio_server_writes_only_json_rpc_to_stdout`).
* State: two stdio clients get two processes, so a reservation made by one is invisible to the
  other. Two HTTP clients share the process (integration tests show both).
* A legacy request without a session gets HTTP 400 "Missing session ID"; an unknown session 404.
* DNS rebinding protection is on for localhost: a foreign `Host` header gets HTTP 421. Behind a
  proxy, configure the allowed hosts instead of turning it off.

## Run

```
make run-all
PYTHONPATH=01-first-server:02-client:03-transports python -m transports.demo
python -m transports.serve --transport http --port 8765   # long-running, Ctrl+C to stop
```

Tests: `tests/unit/test_03_transports.py`, `tests/integration/test_03_transports.py`, golden file
`03_transports.json`.
