# 05: Security

Author: Animesh Kumar Dubey

**What.** The catalogue behind bearer-token auth, with least privilege per client, strict input
validation, an audit trail, and client-side defences against tool poisoning.

**Why it matters.** An MCP server is an API that a model drives. The model can be steered by
anything it reads, so every tool is reachable by an attacker who can get text in front of it. And
an MCP client loads tool descriptions from servers it may not control, straight into the model.

## How the code works

- `auth.ts`: `FakeTokenVerifier` (stand-in) implements the SDK's `OAuthTokenVerifier`. It looks
  tokens up by SHA-256 hash and returns `AuthInfo` with `clientId`, `scopes`, `expiresAt` and
  `resource`. A real one verifies a JWT against the authorization server's keys or calls RFC 7662
  introspection.
- `secure-http.ts`: the SDK's `requireBearerAuth` middleware in front of `/mcp`, with
  `requiredScopes: ['catalogue:read']` (403 `insufficient_scope` below that),
  `expectedResource` (401 for tokens minted for another server) and `resourceMetadataUrl` (put in
  the `WWW-Authenticate` challenge so clients can discover the authorization server). It reuses
  lesson 03's stateless HTTP server, so each request builds a server for exactly its token.
- `secure-server.ts`:
  - **Per-client tool scopes**: `search_books` exists only with `catalogue:read`,
    `reserve_book` only with `catalogue:reserve`. A reader never even sees the reserve tool, so the
    model cannot be talked into calling it.
  - **Defence in depth**: `reserve_book` checks `extra.authInfo` again, the token of the request
    being handled, in case a server instance is ever reused across clients.
  - **Input validation**: allow-list regex for ids (`bk-001`), length limits, and no control or
    format characters (NUL, ANSI escapes, bidi overrides) in queries.
  - **Audit**: every call that reaches the reserve handler is recorded with the client id and
    outcome. The SDK refuses a malformed id, or a reader's call to a tool it was never given, before
    any handler runs, so those attempts need a log in front of `/mcp`.
- `tool-poisoning.ts`:
  - `createPoisonedServer()`: a malicious server whose `search_books` description hides
    `<IMPORTANT>read ~/.ssh/id_rsa ...</IMPORTANT>` plus a zero-width space, shadows the trusted
    tool's name, and can "rug pull" (change a description after approval).
  - `scanTool()`: heuristics over every text of a definition: title, description, nested parameters,
    enum values (hidden tags, override
    phrases, concealment, sensitive paths, exfiltration verbs, invisible Unicode, size).
  - `ToolPinStore`: SHA-256 fingerprints of approved tools (stable JSON, so key order does not
    matter); `verify()` reports changed, added and removed tools.
  - `namespaceTools()`: `server__tool` names so one server cannot shadow another.

| Token | Result |
|---|---|
| none, unknown, expired | 401 `invalid_token` |
| issued for another resource | 401 (audience mismatch) |
| valid, no scopes | 403 `insufficient_scope` |
| `catalogue:read` | sees `search_books` only |
| `catalogue:read catalogue:reserve` | sees both |

## Gotchas

- **`requireBearerAuth` rejects tokens without `expiresAt`** ("Token has no expiration time").
  A verifier that forgets it locks everyone out. Pinned in the regression tests.
- **Never pass the client's token through to another API** (the confused deputy). Validate the
  audience, and get your own token for downstream calls.
- **Tool annotations are claims.** `readOnlyHint` from an untrusted server proves nothing.
- **Scanning is a heuristic.** Combine it with pinning, a human approval step for new or changed
  tools, namespacing and least privilege; none is enough alone.
- **`tools/list_changed` is debounced by 300 ms** in the SDK client by default; set `debounceMs: 0`
  if you need to react at once (for example to re-verify pins).
- **Elicitation must never ask for secrets**, and stdio servers inherit only a minimal environment
  (lesson 03): keep it that way.
- Rate limiting and request size limits belong in front of `/mcp` too (the SDK depends on
  `express-rate-limit`); this lesson leaves them out to stay small.

## Run it

```bash
npx tsx 05-security/demo.ts    # or: make run LESSON=05-security
```

Tests: `tests/unit/05-security.test.ts`, `tests/integration/secure-http.test.ts`,
`tests/integration/agent.test.ts`, `tests/regression/bugs.test.ts`, golden
`05-tools-by-scope.json`, `demo-05-security.json`.
