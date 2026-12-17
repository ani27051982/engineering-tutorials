# Idempotent Consumer (R)

**What it is.** Brokers deliver *at least once*, so the same message can arrive twice.
`IdempotentMessageConsumer` remembers the ids it has processed and skips a message whose id
it already knows. Two details make or break it:

1. **Same transaction.** The handler writes through a `ConsumerTransaction`; its writes and
   the message id are committed together, only if the handler returns without error. A
   failed handler leaves no write behind and no id recorded, so the redelivery is
   processed. `RecordFirstConsumer` (DO NOT COPY) records the id first: when the effect
   then fails, the redelivery is skipped and the effect is lost.
2. **Bounded memory.** Ids are forgotten `retention_ms` after they were processed,
   measured by an injected clock (a function returning ms, as in `../circuitbreaker`). An
   id exactly `retention_ms` old is forgotten, and a duplicate does not refresh the time.
   The window must be longer than the broker's longest redelivery delay.

Behaviour matches `fixtures/regression/idempotentconsumer.json`; the exact rules are in
`designpatterns/contracts/microservices_data.md`. (`IdempotentConsumer` in `../outbox` is
the minimal version without these two.)

## Trade-offs

| Pros | Cons |
|---|---|
| Duplicates are harmless; works with any broker | Needs storage for ids, in the same database as the effect |
| Bounded memory | A duplicate later than the window is processed again |

Effects outside the database (an email, a call to another service) cannot join the
transaction; make them idempotent too, e.g. with an idempotency key.

## API

| Name | Purpose |
|---|---|
| `Message(message_id, body)` | A message (a list) |
| `IdempotentMessageConsumer$new(handler, clock, retention_ms)`: `handle(message)`, `value(key)`, `remembered()`, `duplicates()` | `handle` returns TRUE (processed) or FALSE (duplicate) and re-signals a handler error; `retention_ms <= 0` → `invalid_argument_error` |
| `ConsumerTransaction`: `get(key)` (0 if absent), `put(key, value)` | Staged writes passed to `handler(message, tx)` |
| `RecordFirstConsumer$new(handler)`: `handle()`, `value()` | The bug, kept for comparison |

## Usage

```r
billing <- IdempotentMessageConsumer$new(function(m, tx) {
  tx$put("acct", tx$get("acct") + as.numeric(m$body))
}, clock = function() 0, retention_ms = 60000)
billing$handle(Message("m1", "500")) # TRUE
billing$handle(Message("m1", "500")) # FALSE: duplicate
billing$value("acct")               # 500
```

## Common mistakes

* Recording the id before the effect, or in a separate transaction after it.
* Keeping ids forever, or for less than the redelivery window.
* De-duplicating on the body instead of a message id: two equal payments are not a duplicate.

## How to run

`idempotentconsumer.R` ends with a demo that exercises this lesson and prints each step;
it sits in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed
as a script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/idempotentconsumer/idempotentconsumer.R
```
