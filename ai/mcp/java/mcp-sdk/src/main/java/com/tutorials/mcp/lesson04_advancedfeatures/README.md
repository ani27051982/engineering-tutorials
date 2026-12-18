# 04-advanced-features

Author: Animesh Kumar Dubey

## What

The features where the **server** talks first:

* **Sampling** (`write_blurb`): the server asks the client's model to write a blurb
  (`exchange.createMessage`). The host answers with a deterministic stand-in
  (`fakes/FakeSamplingModel`, clearly labelled).
* **Elicitation** (`reserve_with_confirmation`): the server asks the user to confirm and pick a
  pickup branch (`exchange.createElicitation` with a form schema). Accept, decline and cancel are
  all handled.
* **Progress** (`reindex_catalogue`): one `notifications/progress` per book, only when the caller
  sent a `progressToken`.
* **Logging**: `notifications/message` at INFO, DEBUG and WARNING, filtered by the level the client
  set with `logging/setLevel`.

## Why

These turn a tool from a function call into a conversation: a server can borrow intelligence it
does not host, ask the human before a side effect, and keep a long job observable.

## How the code works

`AdvancedCatalogueServer` adds three tools to the lesson 01 server. Each one checks the client's
capabilities first (`exchange.getClientCapabilities()`) and returns an `isError` result if the
client cannot sample or elicit, instead of failing the call. `AdvancedFeaturesDemo.open(user)`
builds a client with a sampling handler, an elicitation handler (a scripted user) and consumers
for progress and log notifications.

Sampling follows least privilege: `includeContext NONE`, a small `maxTokens`, model *preferences*
not a model name. The host's policy (in `FakeSamplingModel`) refuses requests that ask for other
servers' context or too many tokens. The server validates the elicited answer against its own
enum, because the client could send anything.

## Gotchas

* **Notifications arrive out of order, and after the call returns.** The sync client runs each
  notification consumer on Reactor's `boundedElastic` pool, so progress 4 can be seen before 3, and
  the last ones can land after `callTool` returned. The demo waits with `support/Await` (bounded)
  and sorts by progress value. Never assert on arrival order.
* Progress is opt-in per request: no `progressToken`, no progress notifications.
* The default client log level is INFO on the server side. DEBUG messages are dropped until the
  client asks for them.
* Log messages go **to the client**, not to a private log. Never put secrets in them.
* **Deprecated from protocol 2026-07-28 (SEP-2577):** sampling and server-to-client logging. The
  SDK marks `createMessage`, `loggingNotification`, `setLoggingLevel` and the `logging` capability
  `@Deprecated`, and recommends stderr or OpenTelemetry for logs. They still work with 2025-11-25,
  which this lesson uses, so the code isolates them behind `@SuppressWarnings("deprecation")`.
  The SDK's `io.modelcontextprotocol.modern` package implements 2026-07-28 (stateless, no
  `initialize` handshake); it is not covered here.

## Run

```bash
make run DEMO=lesson04_advancedfeatures.AdvancedFeaturesDemo
```

Tests: `AdvancedFeaturesTest` (unit, in-memory), `HttpTransportTest.serverToClientRequestsWorkOverHttp`
(integration: sampling and elicitation over real Streamable HTTP), `DemoOutputGoldenTest` and the
`tools_advanced.json` / `tool_fingerprints.json` goldens (regression).
