# 02 Client: discover, call, read, handle errors

Author: Animesh Kumar Dubey

## What

A client-side toolkit (`client_basics/client.py`) used against lesson 01's server:
`list_all_tools()` (follows pagination cursors), `call_tool_checked()` (turns `is_error` into an
exception), `first_text()`, and `explore()`, which walks every feature and returns a transcript.

## Why

Every MCP host (an IDE, a desktop app, an agent framework) does the same few things: connect,
learn what the server offers, call tools, read resources, fetch prompts, and cope when something
fails. There are **three different failure channels** and a client must handle each one.

## How the code works

* `mcp.Client(...)` accepts a server object (in memory), a URL, `StdioServerParameters` or a
  transport. `async with Client(...)` connects and, on the modern protocol, runs `server/discover`
  instead of the old `initialize` handshake. `client.server_capabilities` says which feature
  families exist; check before calling.
* `list_all_tools()` loops on `next_cursor` with a hard page cap, because a buggy or hostile
  server can return a cursor forever (unit test `test_list_all_tools_refuses_an_endless_cursor_chain`).
* The three failure channels, all exercised by `explore()`:
  1. **Tool error** (`result.is_error`): the tool ran and failed, for example the book is on loan.
     Feed it back to the model; it is information, not a crash.
  2. **Argument validation error**: also an `is_error` result, produced before the function ran.
  3. **Protocol error** (`MCPError` with a JSON-RPC code): an unknown resource, or a prompt
     argument that names no book (both `-32602`). These are bugs or bad input on the client side.
* Unknown *tool* names come back as an `is_error` result ("Unknown tool: X"), not as an exception.

## Gotchas

* Do not assume `content[0]` is text: content can be text, images, audio or embedded resources.
  Prefer `structured_content` when the tool declares an `outputSchema`.
* Validation errors echo the rejected input (`input_value=...`). Never put secrets in arguments.
* Capabilities are per connection: a client must not call `prompts/get` on a server that did not
  declare prompts.

## Run

```
PYTHONPATH=01-first-server:02-client python -m client_basics.client
```

Tests: `tests/unit/test_02_client.py`, golden file `02_client_transcript.json`.
