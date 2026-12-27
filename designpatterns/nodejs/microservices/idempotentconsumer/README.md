# Idempotent Consumer (Node.js)

**What it is.** Brokers deliver *at least once*, so a message can arrive twice.
`IdempotentMessageConsumer` remembers the ids it has processed and skips a
known id, so a billing handler charges each message once. (The outbox lesson
has a minimal de-duplicating consumer; this one adds the transaction and the
retention window.)

Behaviour matches `fixtures/regression/idempotentconsumer.json`; the exact
rules are in `designpatterns/contracts/microservices_data.md`.

**How it works.** The handler writes through a `ConsumerTransaction`. On
success the writes and the message id commit together; if the handler throws,
the writes are discarded, the id is **not** recorded and the error
propagates, so a redelivery tries again. `RecordFirstConsumer` shows the bug
this prevents: it records the id first, the handler fails, and the
redelivery is skipped. Memory stays bounded: an id is forgotten `retentionMs`
after it was processed, on an injected clock (exactly `retentionMs` old is
forgotten). The window must be longer than the broker's longest redelivery
delay.

**When to use it.** Any consumer of an at-least-once broker whose effect is
not naturally idempotent (charging, emailing, incrementing).

## Trade-offs

- **Pro:** effectively-once processing; retries become safe.
- **Con:** processed ids need storage, in the same database as the effect.
- **Con:** the retention window trades memory for a documented risk of late duplicates.
- **Con:** ids must be stable across redeliveries (chosen by the sender).

## API

| Member | Description |
|---|---|
| `new Message(messageId, body)` | frozen |
| `ConsumerTransaction` | `get(key)` (0 if absent), `put(key, value)`, `writes()` |
| `new IdempotentMessageConsumer(handler, clock, retentionMs)` | `handler(message, tx)` is synchronous (a promise is not awaited) and throws to fail; `handle(message)` → `true` / `false` for a duplicate; `value(key)`, `remembered()`, `duplicates()`; `RangeError` if `retentionMs <= 0` |
| `new RecordFirstConsumer(handler)` | the bug, kept for comparison |

## Usage

```js
let now = 0;
const billing = new IdempotentMessageConsumer((m, tx) => {
  const [account, amount] = m.body.split(':');
  tx.put(account, tx.get(account) + Number(amount));
}, () => now, 60000);
billing.handle(new Message('m1', 'acct-1:500')); // true
billing.handle(new Message('m1', 'acct-1:500')); // false: duplicate
billing.value('acct-1'); // 500
```

## Common mistakes

- Recording the id before the effect, or after it in a separate step.
- Keeping ids forever, or a retention window shorter than the redelivery delay.
- De-duplicating on the body instead of a sender-chosen id.

## How to run

`idempotent-consumer.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/idempotentconsumer/idempotent-consumer.js
```
