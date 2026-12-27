# 04: Sampling, elicitation, progress, cancellation and logging

Author: Animesh Kumar Dubey

**What.** Three tools on top of the lesson-01 server that need more than request and response:

| Tool | Feature | Direction |
|---|---|---|
| `recommend_book` | **sampling**: the server asks the client's model for a completion | server to client request |
| `reserve_with_confirmation` | **elicitation**: the server asks the user a structured question | server to client request |
| `export_catalogue` | **progress**, **logging**, **cancellation** | notifications both ways |

**Why it matters.** Sampling lets a server use an LLM without holding an API key or paying for it:
the host's model answers, under the user's control. Elicitation keeps a human in the loop for a
decision the model should not make alone. Progress and cancellation make long tools usable.

## How the code works

- `server.ts`
  - Capabilities are checked before any server-to-client request:
    `getClientCapabilities()?.sampling` and `?.elicitation?.form`. Without them the tool returns a
    readable `isError` result instead of failing deep inside the SDK.
  - Requests made from inside a tool pass `relatedRequestId: extra.requestId` (over HTTP they ride
    the same SSE stream as the tool call) and `signal: extra.signal` (cancelling the tool call
    cancels them too).
  - `recommend_book` treats the model's answer as untrusted input: it accepts only an id it offered.
  - `reserve_with_confirmation` re-checks availability after the user answers, because time passed.
  - `export_catalogue` sends `notifications/progress` only when the caller passed a progress token,
    logs through `sendLoggingMessage` (filtered by the level the client set with
    `logging/setLevel`), and stops in `abortableSleep` when `notifications/cancelled` arrives.
- `client.ts` advertises a capability only for handlers it was given and registers them with
  `setRequestHandler(CreateMessageRequestSchema | ElicitRequestSchema, ...)`.
- `fakes.ts` (stand-ins): `FakeSamplingModel` picks a book with a lookup table, `ScriptedUser` plays
  back form answers. A real host shows the sampling request to the user and calls its own model.
- `ordered-transport.ts`: see the first gotcha.

## Gotchas

- **Progress notifications can be lost over stdio and HTTP (SDK 1.32.3).** The client handles a
  response synchronously but notification handlers in a microtask. If one read contains the last
  progress lines and the response, the response deletes the progress handler first and the SDK
  reports "unknown token". `withOrderedDelivery(transport)` delivers each message in its own
  macrotask and fixes it; a regression test reproduces the race deterministically.
- **Cancellation is a request, not a kill.** The client rejects at once (as `McpError`
  `RequestTimeout` with your reason), sends `notifications/cancelled`, and ignores any late reply.
  The server must watch `extra.signal`; work that ignores it keeps running.
- **Logging filters by session.** The level is stored per session id; without a session (stdio,
  in memory) there is one level for the connection. Messages sent outside a request are not
  related to it, so on stateful HTTP they travel on the GET stream.
- **Elicitation is not for secrets.** The spec forbids asking for passwords or tokens in a form.
  Accepted content is validated against `requestedSchema` by the SDK; `decline` and `cancel` carry
  no content.
- **`elicitation: {}` still means form mode** (normalised for older clients), but URL mode needs
  an explicit `url: {}`. Declaring `form: {}` is clearer.
- **Sampling and logging are deprecated from protocol 2026-07-28** (SEP-2577, with roots). SDK 1.32
  speaks 2025-11-25, where they work as shown. The specification's advice for new servers: call a model
  provider directly, and log to stderr or OpenTelemetry.
- Sampling `modelPreferences` are hints. The client chooses the model and may change the prompt.

## Run it

```bash
npx tsx 04-advanced-features/demo.ts    # or: make run LESSON=04-advanced-features
```

Tests: `tests/unit/04-advanced.test.ts`, `tests/integration/stdio.test.ts` (across a process via
`stdio-entry.ts`), `tests/integration/http.test.ts` (over SSE), `tests/regression/bugs.test.ts`,
golden `04-tools-list.json`, `demo-04-advanced-features.json`.
