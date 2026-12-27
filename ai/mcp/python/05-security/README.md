# 05 Security: auth, scopes, validation, tool poisoning

Author: Animesh Kumar Dubey

## What

The library server as an OAuth 2.1 protected resource, with per-tool scopes, strict input
validation, and a client-side guard against poisoned tool descriptions. Everything is offline.

* `mcp_security/auth.py`: `FakeAuthorizationServer` (a **stand-in** identity provider that signs
  tokens with HMAC) and `HmacTokenVerifier`, the SDK `TokenVerifier` that checks signature, issuer
  and expiry and maps claims onto `AccessToken`.
* `mcp_security/server.py`: `build_secure_server()` with `AuthSettings`, the `ScopePolicy`
  middleware, and `suggest_purchase` (ISBN-13 pattern plus checksum, length limits, no control or
  bidi characters).
* `mcp_security/poisoning.py`: a malicious "citation-helper" server and `ToolGuard`.

## Why

An MCP server is an API that a model drives. Authentication answers "who is calling",
scopes answer "which tools may this caller use", validation stops bad input at the edge, and
tool poisoning is the MCP-specific risk: **tool descriptions are untrusted text that goes straight
into the model's context**.

## How the code works

* `MCPServer(token_verifier=..., auth=AuthSettings(issuer_url, resource_server_url,
  required_scopes=["catalogue:read"], validate_token_resource=True))`. Over HTTP the SDK then:
  * answers 401 with `WWW-Authenticate: Bearer ... resource_metadata="..."` when the token is
    missing or the verifier returns `None`;
  * serves Protected Resource Metadata at `/.well-known/oauth-protected-resource/mcp`, which tells
    clients which authorization server to use;
  * answers 403 `insufficient_scope` when `required_scopes` are missing;
  * refuses a token whose audience (`resource`) is another server (RFC 8707). This stops a token
    you gave server A being replayed against server B.
* The verifier never raises and never says why a token failed (that would be an oracle). It uses
  `hmac.compare_digest`, on bytes, because a `str` with non-ASCII characters makes it raise. Reasons
  go to an operator list for the tests.
* The 30 s leeway is added to `expires_at` too: the SDK compares that value with the clock again.
* `ScopePolicy` is MCP-level middleware (`async (ctx, call_next)`). It refuses `tools/call` for a
  tool the token's scopes do not grant (fail closed: a tool missing from the map is denied) and
  filters `tools/list`, so a read-only client never even sees `reserve_book`. The token comes from
  `get_access_token()`; unit tests inject one.
* `ToolGuard` (client side) scans every text of a definition (title, description, nested parameters,
  enum values) for hidden instruction tags, override attempts,
  secrecy demands, sensitive paths and invisible Unicode; flags a tool that **shadows** a trusted
  server's tool name; pins a SHA-256 fingerprint of the definition at approval, so a
  later change (a "rug pull") or an added tool is caught; and exposes surviving tools namespaced as
  `server__tool`.

Demo result: no token, forged, expired and wrong-audience tokens get 401, a token without the read
scope gets 403, a reader sees only `search_books`, a librarian sees all three tools; poisoned
version 2 of the helper is quarantined entirely.

## Gotchas

* Auth exists only on HTTP. stdio and in-memory connections carry no `Authorization` header: a
  stdio server runs with the user's own rights, so treat it like any local program.
* `resource_server_url` must be the exact URL clients use; the test harness binds the port first
  so the URL is known before the app is built.
* Scopes in `required_scopes` are checked by the SDK for every request; per-tool scopes are yours.
* MCPServer middleware is marked provisional in mcp 2.x. Pin the SDK and keep the tests.
* The SDK logs a warning to stderr for a wrong-audience token. The demo's stdout stays stable.
* Pattern-based scanning is a tripwire, not a proof. Show descriptions to the user at approval,
  pin them, and keep untrusted servers away from tools that can exfiltrate data.

## Run

```
PYTHONPATH=01-first-server:03-transports:05-security python -m mcp_security.demo
```

Tests: `tests/unit/test_05_security.py`, `tests/integration/test_05_security.py`, golden files
`05_security_demo.json`, `05_secure_tools.json`.
