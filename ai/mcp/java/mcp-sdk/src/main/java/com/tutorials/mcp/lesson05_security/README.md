# 05-security

Author: Animesh Kumar Dubey

## What

Two sides of MCP security:

1. **Protecting a server** (`SecureCatalogueServer` on Streamable HTTP): bearer-token
   authentication before any MCP message is read, Origin and Host checks, per-client tool scopes,
   and input validation.
2. **Protecting a host from a server** (`PoisonedServer`, deliberately malicious): a scanner for
   tool poisoning and a pinning check that catches a "rug pull" (a tool that changes after you
   approved it).

## Why

An MCP server is an API that an LLM calls on behalf of a user, and an MCP tool description is text
that goes straight into the model's context. Both directions need defences.

## How the code works

| File | Role |
|---|---|
| `TokenRegistry` | Maps SHA-256 hashes of tokens to a `ClientPrincipal` (id + scopes). Only `Bearer <token>` is accepted. |
| `BearerTokenValidator` | A `ServerHttpHeaderValidator`: first the SDK's `DefaultServerTransportSecurityValidator` (Origin 403, Host 421, against DNS rebinding), then 401 without a known token. |
| `SecureCatalogueServer` | `contextExtractor` puts the principal into `McpTransportContext`; `ScopedTools` uses it. |
| `ScopedTools` | Layer 1, `visibleFor`: a `tools/list` filter, deny by default. Layer 2, `require`: wraps each handler and refuses callers without the scope, answering exactly like an unknown tool so a caller cannot probe for hidden tools. It also validates the arguments, after the scope check: the server's own check runs before any handler and would answer a caller without the scope with the hidden tool's schema errors, so `SecureCatalogueServer` turns it off. Resource templates are guarded too. |
| `InputGuard` | Collapses whitespace, strips invisible and bidirectional control characters, bounds length, checks patterns. Schema validation runs first; this is the second line. |
| `ToolPoisoningScanner` | Reads the titles, the description and every text in the schemas (nested parameters, enum values). Flags hidden instruction tags, override language, sensitive paths, exfiltration hints, invisible characters, oversized text and name shadowing. |
| `ToolPinning` | Fingerprints each approved tool (SHA-256 of its canonical JSON) and reports approved, changed and unknown tools on every `tools/list`. |

## Gotchas

* **A list filter is not access control.** `addToolFilter` hides a tool from `tools/list` only; the
  SDK still runs it when called by name. Enforce scopes in the handler. `KnownPitfallsTest` shows
  the unguarded case reserving a book.
* `notifications/tools/list_changed` is not filtered per client. Hidden tool names can leak through
  it; with filters, prefer `listChanged: false`.
* Hints like `readOnlyHint` are the server's claims. Only trust them from servers you trust, and
  pin what you approved.
* A scanner is a tripwire, not a proof. Pair it with pinning, human approval of writes (lesson 06)
  and least-privilege credentials for the server itself.
* Keep tokens out of logs and out of tool results. Compare hashes, not raw strings.
* For production use OAuth 2.1 as the MCP authorization spec describes (resource metadata,
  audience-bound tokens). The static tokens here only show where the checks belong.

## Run

```bash
make run DEMO=lesson05_security.SecurityDemo
```

Tests: `SecurityTest` (unit), `SecurityHttpTest` (integration over real HTTP), `KnownPitfallsTest`
and `DemoOutputGoldenTest.lesson05Security` (regression).
