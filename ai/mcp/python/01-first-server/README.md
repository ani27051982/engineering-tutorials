# 01 First server: tools, resources and prompts

Author: Animesh Kumar Dubey

## What

A Model Context Protocol server for a small library catalogue, written with the official Python
SDK (`mcp` 2.3.0). It exposes the three server primitives:

| Primitive | Name | Who decides to use it |
|---|---|---|
| Tool | `search_books(query, available_only=False, limit=10)` | the model |
| Tool | `reserve_book(book_id)` | the model |
| Resource | `catalogue://books` (static) | the host application |
| Resource template | `catalogue://books/{id}` | the host application |
| Prompt | `summarise_book(book_id, audience)` | the user (slash command, menu) |

Files: `first_server/catalogue.py` (the domain, no MCP in it) and `first_server/server.py`
(`build_server()` and the demo).

## Why

MCP separates *what a server offers* from *who uses it*. Tools are model-controlled actions,
resources are application-controlled context, prompts are user-controlled templates. Getting the
split right decides what the model can do on its own and what needs a human or the host.

## How the code works

* `build_server(catalogue=None, **options)` returns a fresh `MCPServer` (the 2.x name of the 1.x
  `FastMCP`; `mcp.server.fastmcp` no longer exists). A factory, not a module-level server, so every
  test and every HTTP app gets its own state.
* Tool input schemas come from type hints. `Annotated[str, Field(min_length=1, max_length=100)]`
  becomes `minLength`/`maxLength` in `inputSchema`, and the SDK validates arguments **before** your
  function runs.
* Returning a pydantic model (`SearchResult`, `Reservation`) gives the tool an `outputSchema`, and
  results carry `structured_content` as well as a text block for older clients.
* `ToolAnnotations(read_only_hint=True, open_world_hint=False)` are hints for the host (for example
  "no confirmation needed"). They are not a security boundary.
* Errors: `ToolError` becomes a result with `is_error=True` that the model can read and recover
  from. `ResourceNotFoundError` and `MCPError(INVALID_PARAMS, ...)` become JSON-RPC errors for the
  client. Any other exception is sanitised to a generic message.
* The prompt returns two user messages: the book record as an embedded resource and the
  instruction as text, so the host can show where the context came from.

## Gotchas

* In mcp 2.x the types moved to `mcp_types` with snake_case fields (`input_schema`, `is_error`,
  `structured_content`); the JSON on the wire is still camelCase.
* Raising `ValueError` in a prompt gives `-32603 Internal error` on the modern protocol and code 0
  on the legacy one. Raise `MCPError(INVALID_PARAMS, ...)` for a bad argument (regression test
  `test_unknown_book_in_prompt_is_invalid_params_not_internal_error`).
* An in-process `Client(server)` negotiates protocol `2026-07-28` (no handshake, no session).
  `Client(server, mode="legacy")` pins `2025-11-25`. The unit tests run both.
* Tool descriptions come from docstrings and go to the model verbatim. Write them for a model.

## Run

```
make run-all            # all lessons, or just this one:
PYTHONPATH=01-first-server python -m first_server.server
```

Tests: `tests/unit/test_01_first_server.py`, golden files `01_server_surface.json`, `01_demo.json`.
