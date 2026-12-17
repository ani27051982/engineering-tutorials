# Contract: microservices data patterns (group `microservices_data`)

Reference: `tools/reference/designpatterns_microservices_data.py`, merged into the
fixtures by `build_designpatterns()` in `tools/generate_fixtures.py`. If this
document and the generated fixtures ever disagree, the fixtures win and the
disagreement is a bug to report.

Patterns (category `microservices`, folder names identical in every language):
`databaseperservice`, `cqrs`, `eventsourcing`, `idempotentconsumer`,
`deadletterqueue`. Everything is in-process, synchronous and deterministic:
time is an injected millisecond clock, ids are supplied by the caller.

---------------------------------------------------------------------------------
## 0. Conventions

* Every fixture file is `designpatterns/fixtures/regression/<pattern>.json` with a
  `cases` list. A case is an **operation script** `{"name", <constructor args>?,
  "ops", "expected"}`: build fresh objects for the case, apply each
  `[op, ...args]` in order; `expected[i]` is the result of `ops[i]`.
  * `null`: the operation returns nothing (compare that it did not fail);
  * `"error"`: the operation must fail (exception, `Err`, error value, `stop()`),
    and a failed operation changes nothing;
  * anything else: exact deep equality (ints, strings, booleans, lists, objects).
* Money is integer cents, time is integer milliseconds.
* Op names are snake_case; map them to the language's casing. Class names below
  are the same in every language (`OrderService`, `IdempotentMessageConsumer`,
  ...); methods follow the language's casing (`place_order`, `placeOrder`,
  `PlaceOrder`).
* Errors: the names below are the Python/Java names. Go uses sentinel errors
  (`ErrUnknownCustomer` ...) checked with `errors.Is`, Rust an error enum, Node an
  `Error` subclass, R a condition with a snake_case class
  (`unknown_customer_error` ...). Tests only check *that* an operation failed,
  plus the error kind where this contract names one.

---------------------------------------------------------------------------------
## 1. `databaseperservice`

**Scenario.** An order service and a customer service. Each owns a private
in-memory store that no other code can reach. Placing an order checks the
customer's credit **only** through the customer service's public API
(reserve / release credit), never by reading its tables.

### Names
| Concept | Name | Operations |
|---|---|---|
| customer service | `CustomerService` | `register_customer(customer_id, credit_limit_cents)`, `reserve_credit(customer_id, order_id, amount_cents)`, `release_credit(customer_id, order_id) -> bool`, `available_credit(customer_id) -> int` |
| order service | `OrderService(customers)` | `place_order(order_id, customer_id, amount_cents) -> Order`, `cancel_order(order_id)`, `order_status(order_id) -> "PLACED" \| "CANCELLED"`, `get_order(order_id) -> Order or none` |
| order record | `Order(order_id, customer_id, amount_cents, status)` | immutable value; `OrderStatus` = `PLACED`, `CANCELLED` |
| anti-pattern | `SharedDatabase`, `SharedDatabaseOrderService(db)` | one store with public `customers` rows `{credit_limit_cents, reserved_cents}`; the order service reads and writes them directly (see below) |

### Rules
* `available_credit = credit_limit_cents - sum(reserved amounts)`. A reservation
  is keyed by order id.
* `register_customer`: fails if the id exists or the limit is negative. A limit of
  0 is allowed.
* `reserve_credit`: fails with **`UnknownCustomerError`** for an unknown customer,
  with an invalid-argument error if the amount is `<= 0` or the order id is
  already reserved for that customer, and with **`CreditLimitExceededError`** if
  `amount > available`. **Tie-break:** `amount == available` succeeds.
* `release_credit`: unknown customer fails (`UnknownCustomerError`); releasing an
  order id that holds no reservation returns `false` (idempotent, so a retried
  compensation is harmless); otherwise `true`.
* `place_order` checks, in this order: amount `<= 0` → invalid argument;
  order id already used (any status) → invalid argument; then calls
  `reserve_credit` and propagates its error. On any failure no order is stored.
  `place_order` returns the stored `Order` (the fixtures ignore the value: `null`).
* `cancel_order`: unknown order → **`UnknownOrderError`**; an order that is not
  `PLACED` → invalid state error. Otherwise releases the credit and sets
  `CANCELLED`.
* `order_status` / `get_order`: unknown id → `UnknownOrderError` / none.
* `available_credit`: unknown customer → `UnknownCustomerError`.
* Anti-pattern (unit and regression tests only, not in the fixture): with one
  shared store the order service re-implements the credit rule as
  `amount <= credit_limit_cents` and bumps `reserved_cents` itself, so it ignores
  credit already reserved: two 60.00 orders on a 100.00 limit are both accepted
  and the customer is over-committed. `SharedDatabase.over_committed(customer_id)`
  returns `reserved_cents > credit_limit_cents`.

### Fixture ops
`register_customer`, `place_order` (→ `null`), `cancel_order` (→ `null`),
`order_status` (→ string), `available_credit` (→ int), `reserve_credit`
(→ `null`), `release_credit` (→ bool). One `CustomerService` and one
`OrderService` per case.

---------------------------------------------------------------------------------
## 2. `cqrs`

**Scenario.** A product catalogue. Commands go to a write model that validates
them and appends events to its own event log. A separate read model, a
denormalised list view grouped by category, is updated only by a projector. The
read side is eventually consistent: it changes only when `project()` runs.

### Names
| Concept | Name | Operations |
|---|---|---|
| write model | `CatalogWriteModel` | `create_product(sku, name, category, price_cents)`, `change_price(sku, price_cents)`, `adjust_stock(sku, delta)`, `events_after(position) -> [CatalogEvent]`, `last_position() -> int` |
| events | `ProductCreated(position, sku, name, category, price_cents)`, `PriceChanged(position, sku, price_cents)`, `StockAdjusted(position, sku, delta, quantity)` | positions are 1, 2, 3, ... in append order; `quantity` is the stock level after the adjustment |
| read model | `ProductListView` | `apply(event)`, `list_category(category) -> [ProductRow]`, `categories() -> [str]`, `checkpoint() -> int` (last applied position) |
| row | `ProductRow(sku, name, price_cents, in_stock)` | |
| projector | `CatalogProjector(write_model, view)` | `project() -> int` (events applied), `lag() -> int` (events not yet applied) |

### Rules
* Commands return nothing. Failures raise **`CommandRejectedError`** and append
  no event:
  * `create_product`: empty sku, name or category; `price_cents <= 0`; sku exists.
  * `change_price`: unknown sku; `price_cents <= 0`. (Setting the same price is
    accepted and emits an event.)
  * `adjust_stock`: unknown sku; `delta == 0`; stock would go below 0.
* A new product has stock 0. `in_stock = quantity > 0`.
* `project()` applies, in position order, every event after the view's
  checkpoint and moves the checkpoint; running it again applies nothing (each
  event is applied once). `lag() = last_position - checkpoint`.
* `list_category` returns the rows of that category sorted by sku (ascending,
  plain string order); unknown category → empty list. `categories()` is sorted
  and holds every category that has at least one row.
* The view never reads the write model's state, only its events.

### Fixture ops
`create_product`, `change_price`, `adjust_stock` (→ `null`), `project`, `lag`
(→ int), `list_category` (→ list of `{"sku", "name", "price_cents",
"in_stock"}`), `categories` (→ list of strings).

---------------------------------------------------------------------------------
## 3. `eventsourcing`

**Scenario.** A bank account whose state is never stored. Only events are
stored, in an append-only store with one stream per account and a version per
stream. State is rebuilt by replaying the stream. Every append carries the
version the writer read (optimistic concurrency).

### Names
| Concept | Name | Operations |
|---|---|---|
| store | `EventStore` | `append(stream_id, expected_version, events) -> new_version`, `read_stream(stream_id) -> [RecordedEvent]`, `version(stream_id) -> int`, `read_all(after_position) -> [RecordedEvent]` |
| stored event | `RecordedEvent(stream_id, version, position, event)` | `version` is 1-based per stream, `position` 1-based across all streams |
| events | `AccountOpened(owner)`, `MoneyDeposited(amount_cents)`, `MoneyWithdrawn(amount_cents)`, `AccountClosed()` | type names exactly these strings in `history` |
| aggregate | `BankAccount` | `BankAccount.replay(account_id, recorded_events)`; fields `account_id`, `owner`, `balance_cents`, `is_open`, `version`; decisions `deposit(amount)`, `withdraw(amount)`, `close()` return the new events and change nothing |
| application service | `AccountService(store)` | `open_account(id, owner)`, `deposit(id, amount)`, `withdraw(id, amount)`, `close_account(id)` → new version; `balance(id)`, `history(id)`, `load(id)` |

### Rules
* `version(stream)` is the number of events in it; 0 for a stream that does not
  exist. `append` fails with **`ConcurrencyConflictError`** (carrying stream,
  expected and actual version) if `expected_version != version(stream)`, and with
  an invalid-argument error for an empty event list. A failed append writes
  nothing; a successful one writes all its events (atomic).
* `open_account` fails if the stream already has events (any status).
* `deposit` / `withdraw` / `close_account` fail with **`AccountError`** for an
  unknown account (no `AccountOpened`), a closed account, `amount <= 0`, a
  withdrawal larger than the balance (**no overdraft**; `amount == balance` is
  allowed), or closing with a non-zero balance. Check order: unknown, closed,
  amount, balance. They append with the version they loaded.
* `balance` of an unknown account fails; `history` of an unknown account is `[]`.
* `read_all(after)` returns every event with `position > after` in position
  order (what a projection or a relay subscribes to).

### Fixture ops
`open`, `deposit`, `withdraw`, `close` (→ new version), `balance`, `version`
(→ int), `history` (→ list of type names), `append_deposit(stream, expected,
amount)`: a raw `store.append(stream, expected, [MoneyDeposited(amount)])`
that bypasses the business rules, to show the version check (→ new version).

---------------------------------------------------------------------------------
## 4. `idempotentconsumer`

**Scenario.** A billing consumer receives messages at least once. Each message
`Message(message_id, body)` with body `"<account>:<amount_cents>"` adds the
amount to the account. The consumer records the processed message id **in the
same transaction** as the side effect and skips duplicates. Remembered ids are
forgotten after a retention window on an injected clock, so memory stays bounded.

### Names
| Concept | Name | Operations |
|---|---|---|
| message | `Message(message_id, body)` | |
| transaction | `ConsumerTransaction` | `get(key) -> int` (0 if absent), `put(key, value)` |
| consumer | `IdempotentMessageConsumer(handler, clock, retention_ms)` | `handle(message) -> bool`, `value(key) -> int`, `remembered() -> int`, `duplicates() -> int` |
| the bug | `RecordFirstConsumer(handler)` | `handle(message) -> bool`, `value(key) -> int`: records the id **before** running the handler |

`handler(message, tx)` performs the side effect through `tx` and raises / returns
an error to fail.

### Rules
* `retention_ms <= 0` → invalid-argument error at construction.
* `handle`: first forget every id with `now - processed_at >= retention_ms`
  (tie-break: exactly `retention_ms` old is forgotten). If the id is remembered:
  count a duplicate, return `false`, run nothing. Otherwise run the handler on a
  transaction; if it fails, discard every write **and** do not record the id,
  then propagate the error; if it succeeds, commit the writes and the id (with
  the current time) together and return `true`.
* A duplicate does not refresh the remembered time.
* `remembered()` purges expired ids first, then counts.
* After the window a redelivered id is processed again: the window must be
  longer than the broker's longest redelivery delay.
* `RecordFirstConsumer` records the id, then applies the handler's writes
  directly. When the handler fails, the id stays recorded, so the redelivery is
  skipped and the effect is lost (named regression test in every language).

### Fixture ops
Case field `retention_ms`; the clock starts at 0. The test's handler parses the
body, fails for an amount `<= 0`, writes `tx.put(account, tx.get(account) +
amount)` and then, if `fail_next` was armed, disarms it and fails (so a missing
rollback would leak the write). Ops: `handle(id, body)` (→ bool), `fail_next`
(→ `null`), `balance(account)` (→ `value(account)`), `advance(ms)` (→ `null`),
`remembered`, `duplicates` (→ int).

---------------------------------------------------------------------------------
## 5. `deadletterqueue`

**Scenario.** A consumer with a maximum number of delivery attempts. A failing
(poison) message is retried and then moved to a dead letter queue together with
the failure reason and the attempt count. Messages behind it are still
processed. `redrive` moves dead letters back to the work queue after a fix.

### Names
| Concept | Name | Operations |
|---|---|---|
| message | `QueueMessage(message_id, body, attempts)` | `attempts` = deliveries so far (the handler sees the current one, 1-based) |
| work queue | `WorkQueue` | `publish(message_id, body)`, `depth() -> int` |
| dead letter | `DeadLetter(message_id, body, reason, attempts)` | |
| dead letter queue | `DeadLetterQueue` | `entries() -> [DeadLetter]`, `size() -> int`, `redrive(into) -> int` |
| outcome | `Delivery(message_id, outcome, attempt)`, outcome `ACKED`, `RETRIED`, `DEAD_LETTERED` | fixture strings `"acked"`, `"retried"`, `"dead_lettered"` |
| consumer | `RetryingConsumer(queue, dead_letters, handler, max_attempts)` | `process_next() -> Delivery or none`, `drain() -> [Delivery]`, `acked() -> [message_id]` |

### Rules
* `max_attempts < 1` → invalid-argument error at construction.
* `process_next`: empty queue → none. Otherwise take the head, increment its
  `attempts`, call the handler. Success → acknowledged (removed, id appended to
  `acked`). Failure with `attempts < max_attempts` → put back at the **tail**,
  so later messages are not blocked behind it. Failure with `attempts ==
  max_attempts` → append `DeadLetter(id, body, reason, attempts)` where `reason`
  is the error message.
* `drain` calls `process_next` until the queue is empty and returns the
  deliveries (it always ends: every message is acked or dead-lettered within
  `max_attempts` deliveries).
* `redrive(queue)` moves every dead letter, in dead-letter order, to the tail of
  the work queue with `attempts` reset to 0, empties the DLQ and returns the
  count.
* Publishing the same id twice is allowed (at-least-once delivery upstream).

### Fixture
Top level: `invalid_max_attempts` (each must fail at construction) and `cases`
with field `max_attempts`. The test's handler: a body starting with `poison`
fails with reason `"cannot process <body>"` until `deploy_fix` ran; a body
`flaky:N` fails with reason `"temporary failure"` while the current attempt is
`<= N`; anything else succeeds. Ops: `publish` (→ `null`), `process` (→ `{"id",
"outcome", "attempt"}` or `null` when empty), `drain` (→ list of those),
`dead_letters` (→ list of `{"id", "body", "reason", "attempts"}`), `deploy_fix`
(→ `null`), `redrive` (→ int), `depth` (→ int), `processed` (→ `acked()`).
