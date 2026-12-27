# Model Context Protocol in TypeScript

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/ai--mcp-typescript.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/ai.yml)

Author: Animesh Kumar Dubey

Six lessons on the **official MCP TypeScript SDK**, from a first server to an agent loop. The same
six folder names exist in the Python and Java versions of this section, and all of them use one
example domain: a small **library catalogue** (books with `id`, `title`, `author`, `year`,
`available`), with tools `search_books` and `reserve_book`, the resource
`catalogue://books/{id}` and the prompt `summarise_book`. Open a lesson here, then the same folder
in another language, and compare.

Everything runs **offline**: deterministic stand-ins replace the model (sampling, agent) and the
user (elicitation), HTTP servers bind to `127.0.0.1` on a free port, and stdio servers are child
processes of the same `node` binary. No API key, no network after `npm ci`.

## Lessons

| Lesson | What it teaches | Tests |
|---|---|---|
| [`01-first-server`](01-first-server/) | `McpServer`: tools with zod input schemas, structured output (`outputSchema` / `structuredContent`), tool errors vs protocol errors, static and templated resources, prompts, completion, annotations | unit `01-first-server`, golden `01-*`, demo |
| [`02-client`](02-client/) | `Client`: initialize, paginated `tools/list`, calling tools, reading resources, getting prompts, classifying tool / protocol / timeout / transport failures | unit `02-client`, integration `stdio`, demo |
| [`03-transports`](03-transports/) | stdio (client spawns the server) and Streamable HTTP, stateful sessions vs stateless, JSON responses, session termination, `Host` and `Origin` checks | unit `03-transports`, integration `stdio`, `http`, demo |
| [`04-advanced-features`](04-advanced-features/) | sampling with a deterministic client-side handler, form elicitation, progress notifications, cancellation with `AbortSignal`, logging levels, a fix for lost progress notifications | unit `04-advanced`, integration `stdio`, `http`, regression, demo |
| [`05-security`](05-security/) | bearer auth with the SDK's `requireBearerAuth` and a fake verifier, audience check, per-client tool scopes, input validation, audit, tool poisoning (scan, pin, namespace) | unit `05-security`, integration `secure-http`, `agent`, regression, demo |
| [`06-mcp-with-agent`](06-mcp-with-agent/) | a hand-written agent loop with a fake model: tool discovery over MCP, policy hook, error feedback, step budget | unit `06-agent`, integration `agent`, golden transcript, demo |

Shared code: `shared/catalogue.ts` (the domain, no MCP) and `shared/harness.ts` (in-memory wiring,
demo runner). Test support lives in `tests/support/`.

## Versions

| Component | Version |
|---|---|
| Node.js | 22 (`engines: >=22`) |
| `@modelcontextprotocol/sdk` | 1.32.3 (latest 1.x; protocol 2025-11-25) |
| `zod` | 4.6.7 (the SDK accepts `^3.25 \|\| ^4.0`) |
| `express` | 5.3.0 (used by the SDK's `createMcpExpressApp` and `requireBearerAuth`) |
| `typescript` | 7.1.2 (type-check only, `make typecheck`) |
| `tsx` | 4.23.16 (runs the `.ts` files directly) |
| `@types/node`, `@types/express` | 22.20.8, 5.0.6 |
| Test runner | Node's built-in `node:test` (as in `dsa/nodejs`) |

All versions are pinned exactly in `package.json`, and `package-lock.json` is committed.

## Running

```bash
make install            # npm ci
make test               # unit, integration, regression
make test-unit          # InMemoryTransport only, no processes or sockets
make test-integration   # real stdio child processes and real local HTTP servers
make test-regression    # golden JSON (tests/regression/golden/) and named bug regressions
make golden             # rewrite the golden files (GOLDEN_UPDATE=1); review the diff
make typecheck          # tsc --noEmit over lessons and tests
make run-all            # every lesson's demo
make run LESSON=05-security
```

Suites are selected by **tag**, not by folder: every top-level `describe` starts with `[unit]`,
`[integration]` or `[regression]`, and each target runs all of `tests/` with
`--test-name-pattern`. A suite that does not match is skipped together with its hooks, so no
server or child process starts for it. (The runner also counts each skipped file as one passing
entry, so its totals are a little higher than the real number of tests: 60 unit, 19 integration,
23 regression.)

CI needs only Node 22: `npm ci`, then `make typecheck test run-all` in this folder. No services,
no environment variables, no apt packages.
