# 01: A first MCP server

Author: Animesh Kumar Dubey

**What.** An MCP server for the shared library catalogue, built with the official TypeScript
SDK's `McpServer`. It exposes the three server primitives:

| Primitive | Here | Who decides to use it |
|---|---|---|
| Tool | `search_books`, `reserve_book` | the model (the host asks the user before risky calls) |
| Resource | `catalogue://books` (static), `catalogue://books/{id}` (template) | the application (attach as context) |
| Prompt | `summarise_book` | the user (picks it from a menu or slash command) |

**Why it matters.** Tools, resources and prompts look similar but are controlled by different
parties. Putting read-only data behind a resource instead of a tool keeps it out of the model's
action space; putting a workflow in a prompt makes it a user choice, not a model choice.

## How the code works

- `server.ts` has `registerLibraryFeatures(server, catalogue)`, which later lessons reuse on servers
  built with extra capabilities, and `createLibraryServer()` for a ready server.
- **Input schemas** are zod raw shapes (`{ query: z.string()..., limit: z.number()... }`). The SDK
  turns them into JSON Schema for `tools/list` and validates every call before your handler runs,
  so the handler receives typed, defaulted arguments (`limit` is 5 when the caller omits it).
- **Structured output**: each tool declares an `outputSchema` and returns both a text block (for
  older clients and for the model) and `structuredContent` (for code). The SDK validates
  `structuredContent` against the schema on the server, and the client validates it again with ajv.
- **Tool errors**: a domain failure (`ALREADY_RESERVED`) is returned as `isError: true` with a
  readable message. That is a result the model can read and recover from, not a JSON-RPC error.
- **Templated resource**: `ResourceTemplate('catalogue://books/{id}', { list, complete })`. `list`
  makes every book appear in `resources/list`; `complete` answers `completion/complete` for `{id}`.
- **Prompt**: arguments are strings on the wire, so the schema uses `z.string()` and `z.enum()`.
  The book travels as an embedded `resource` content block, which hosts can render and cache.
- **Annotations** (`readOnlyHint`, `idempotentHint`, ...) are hints for the host's UI and
  confirmation policy. They are claims made by the server, so a client must not trust them from an
  untrusted server (lesson 05).

## Gotchas

- **Validation failures are tool results, not protocol errors.** In SDK 1.32 a call with bad
  arguments, or to an unknown tool, comes back as `isError: true` with text such as
  `MCP error -32602: Input validation error: ...`. Code that only catches exceptions misses them.
  Pinned in `tests/regression/bugs.test.ts`.
- **Resource-not-found codes differ.** Protocol 2025-11-25, which this SDK speaks, says `-32002`; the
  SDK answers an unmatched URI with `-32602`, and protocol 2026-07-28 made `-32602` the code for every
  missing resource. This server throws `-32002` for an unknown book id; clients should handle both.
- **Returning `structuredContent` that does not match `outputSchema`** turns the call into an
  `isError` result ("Output validation error"). Keep the schema and the handler in one place.
- **An error result skips output validation**, so a tool with an `outputSchema` may return
  `isError` without `structuredContent`. Clients must check `isError` before reading it.
- `registerTool` / `registerResource` / `registerPrompt` are the current API; `tool()`,
  `resource()` and `prompt()` still work but are deprecated.

## Run it

```bash
npx tsx 01-first-server/demo.ts    # or: make run LESSON=01-first-server
```

Tests: `tests/unit/01-first-server.test.ts`, golden `01-tools-list.json`,
`01-resources-prompts.json`, `demo-01-first-server.json`.
