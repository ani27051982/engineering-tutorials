# Idempotent Consumer

**Delivery is at least once, so duplicates will arrive. Record each processed
message id in the same transaction as the side effect, and skip ids you
already know.**

```text
m1 -> id new   -> handler runs on a transaction -> commit writes + id together -> true
m1 -> id known -> skipped, duplicates + 1                                       -> false
m2 -> handler fails -> writes discarded, id NOT recorded -> error (the redelivery retries)
```

Behaviour matches `fixtures/regression/idempotentconsumer.json`; the exact rules are in
`designpatterns/contracts/microservices_data.md`.

## The problem it solves

A broker redelivers a message when an acknowledgement is lost or the consumer
crashes before acknowledging. A billing consumer that is not idempotent
charges the customer twice.

## How it works

- `IdempotentMessageConsumer(handler, clock, retention_ms)` keeps its own
  state (here: account balances) and a table of processed message ids with the
  time each was processed.
- `handle(message)`: a known id is counted as a duplicate and returns false
  without running the handler. Otherwise the handler runs against a
  `ConsumerTransaction` (`get`, `put`). On success the writes **and** the id
  are committed together and `handle` returns true. If the handler fails, both
  are discarded and the error propagates, so the redelivered message is
  processed later.
- `RecordFirstConsumer` shows the bug this prevents: it records the id first;
  when the effect then fails, the redelivery is skipped as a "duplicate" and
  the effect is lost.
- Memory is bounded: an id is forgotten once `now - processed_at >=
  retention_ms` on the injected clock. A duplicate does not refresh the time.
  A duplicate that arrives after the window is processed again, so the window
  must be longer than the broker's longest redelivery delay.

## When to use

- Any consumer of an at-least-once channel (queues, the relay of `../outbox`,
  webhooks, client retries) whose side effect is not naturally idempotent:
  money, counters, e-mails.

## Trade-offs

- Pro: effectively-once processing on top of at-least-once delivery, without
  distributed transactions.
- Con: the processed-ids table must live in the same database as the business
  data. Effects outside it (an e-mail, a call to another API) cannot join the
  transaction and need their own idempotency key.
- Con: the retention window trades memory against how late a duplicate may
  arrive.
- Alternative: make the effect itself idempotent ("set status to PAID"
  instead of "add 5").

## API

| Member | Meaning |
|---|---|
| `Message(message_id, body)` | Frozen dataclass |
| `ConsumerTransaction` | `get(key) -> int` (0 if absent), `put(key, value)` |
| `IdempotentMessageConsumer(handler, clock, retention_ms)` | `handle(message) -> bool`, `value(key) -> int`, `remembered() -> int`, `duplicates() -> int`; `ValueError` if `retention_ms <= 0` |
| `Handler` | `Callable[[Message, ConsumerTransaction], None]`; raise to fail |
| `RecordFirstConsumer(handler)` | The bug, kept for comparison: `handle`, `value` |

## Usage

```python
from microservices.idempotentconsumer import ConsumerTransaction, IdempotentMessageConsumer, Message

def charge(message: Message, tx: ConsumerTransaction) -> None:
    account, amount = message.body.split(":")
    tx.put(account, tx.get(account) + int(amount))

now = [0]
consumer = IdempotentMessageConsumer(charge, lambda: now[0], retention_ms=60_000)
assert consumer.handle(Message("m1", "ann:500")) is True
assert consumer.handle(Message("m1", "ann:500")) is False  # redelivered: skipped
assert consumer.value("ann") == 500
now[0] = 60_000
assert consumer.remembered() == 0  # forgotten after the retention window
```

## Common mistakes

- Recording the id before the side effect (lost effects), or in a separate
  step after it (double effects after a crash).
- De-duplicating on a hash of the payload instead of a sender-assigned id: two
  genuine, identical payments look like one.
- Keeping ids forever, or for less time than the broker may redeliver.
- Letting a failed handler's partial writes survive.

## How to run

The `main()` at the end of [consumer.py](consumer.py) is a runnable demo
(duplicate deliveries are skipped, a failed handler is retried, ids expire
after retention); run it from the language folder:

```bash
cd designpatterns/python
python3 -m microservices.idempotentconsumer.consumer
```
