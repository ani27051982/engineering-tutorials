# Design an e-commerce checkout (Node.js)

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/nodejs--system-design-full-systems-ecommerce-checkout.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/nodejs.yml)

Author: Animesh Kumar Dubey

A shop sells T-shirts, lamps and, twice a year, a limited sneaker. A
shopper fills a cart as a guest, signs in, picks an address and a
shipping option, enters a promotion code and presses **Pay**. Behind that
button the shop has to price the cart again (the price shown an hour ago
may be stale), pick the best allowed combination of promotions, compute
tax per line, hold stock in one or more warehouses, put a hold on the
card, turn the holds into an order and tell the warehouses to ship, and
it has to do all of that across services that time out, crash and
deliver messages twice. Done naively, a retried submit creates two
orders, two shoppers buy the last lamp, a shopper who walks away keeps
the stock locked forever, a crash leaves money held on a card with no
order, and a flash sale of 10,000 sneakers sells 10,000 pairs to bots or
sells 12,000. This lesson is the senior "design an e-commerce checkout"
interview with working code: an orchestrated **saga** with an
**outbox**, **compensations** and an **idempotency key on every step**,
inventory **reservations with a TTL** across several warehouses with
**split shipments**, **authorize now, capture on shipment**, two payment
processors with **status queries before retries**, graceful
degradation, partitioned stores, and a **flash sale** with bucketed
stock and a waiting room, all measured on a virtual clock.

There is no basic version of this lesson elsewhere in the repo; this
lesson is the full system. The pieces it combines each have a lesson of
their own:
[payment-system](../../payment-system/) (a payment service on its own),
[patterns/saga](../../patterns/saga/),
[patterns/transactional-outbox](../../patterns/transactional-outbox/),
[patterns/idempotency-keys](../../patterns/idempotency-keys/),
[scalability/stateless-services](../../scalability/stateless-services/)
(where the cart and sessions live),
[scalability/graceful-degradation](../../scalability/graceful-degradation/) and
[caching-layers/stampede-protection](../../caching-layers/stampede-protection/)
(the crowd that reloads the product page).

This lesson covers:

* **carts**: guest and signed-in carts, merge on login with quantity
  rules (summed, capped at 10 per line and at a product's purchase
  limit), a retried login that must not merge twice, two devices writing
  at once, carts stored by user id in a partitioned key-value store, the
  price shown against the price at checkout (with the stale-price
  anomaly measured), and `CartAbandoned` events;
* **pricing**: address and shipping options, tax per line with an
  order discount spread over lines without losing a cent, and a
  **promotions engine** with stacking rules that searches every valid
  combination for the best one (greedy picks a worse one), plus
  per-user limits (a code used once, one limited sneaker per customer)
  enforced atomically;
* **inventory**: soft holds with a TTL at the start of checkout, a hard
  commit on payment, several warehouses and split shipments, stock of a
  hot SKU split into buckets on different partitions;
* **the checkout saga**: start (price, hold) and pay (authorize, commit,
  create the order) with compensations in reverse (void the
  authorization, release the promotion, release the stock), a saga log
  that answers retries, recovery of sagas whose orchestrator died (or was
  only slow), and the order and its event in one atomic write (outbox);
* **payments**: authorization, capture per shipment, timeouts followed
  by a status query before any retry, fencing, a circuit breaker and a
  second processor as fallback, void when the result stays unknown;
* **what goes wrong without each piece**, each reproduced and measured:
  double orders on a retried submit, oversell, stock leaked by abandoned
  reservations, an authorization never voided, a lost order event, a
  double authorization, a stale price charged;
* **a flash sale** of 10,000 units with 200,000 shoppers: one counter
  against 16 buckets against a waiting room, measuring oversell (always
  0), units sold per second, p99 checkout latency and the share bots get;
* **partitioning** (orders by order id, carts by user id, inventory by
  sku + warehouse + bucket), rebalancing, **read-your-writes** on "my
  orders", metrics, logs, a deterministic load test and a capacity plan.

## When to use it, and when not to

Use this design when:

* money moves and stock is limited: an order must never be charged
  twice, never be sold past the stock, and never leave a hold on a card;
* the checkout touches several services or stores that cannot share one
  database transaction (inventory, payments, orders, promotions);
* traffic has spikes (sales, launches) far above the daily average.

Do not use all of it when:

* the shop is small enough for **one relational database**: then cart,
  stock, promotions and the order can be one ACID transaction (`SELECT
  ... FOR UPDATE` on the stock row), and the only distributed step left
  is the payment call, which still needs an idempotency key, a status
  query and a void;
* stock is unlimited (digital goods): no reservations, no oversell;
* you use a hosted checkout (a payment page from the processor, a
  marketplace): the processor runs most of the payment half.

Keep the idempotency keys, the status query before a retry and the void
of an orphaned authorization in every design: they are cheap and every
system that charges cards needs them.

### Requirements

Functional:

1. Guests and signed-in users add, change and remove cart lines; on
   sign-in the guest cart is merged into the user's cart exactly once.
2. `POST /checkout` with an `Idempotency-Key` prices the cart again,
   applies the best combination of promotions, computes shipping and
   tax, and holds the stock (in one or more warehouses) for 15 minutes.
   A price that changed since it was shown is reported (409) with the new
   total, and accepted when the client sends it back.
3. `POST /checkout/{id}/pay` authorizes the card, commits the stock,
   creates the order and clears the cart. The same call again returns
   the same order. A declined card releases everything (402).
4. Each warehouse ships its part; each shipment captures its share of
   the authorization. Every authorization ends captured or voided.
5. "My orders" shows the order the shopper just placed.
6. A flash sale sells exactly the units on sale, fairly: one per
   customer, with bots getting no more than their share of the crowd.

Non-functional (planned at 1x, see the capacity plan):

| | target |
|---|---|
| orders per day | 500,000 (peak hour 6x the average: about 35 orders/s, 49 checkouts started/s) |
| `POST /checkout` latency | p99 under 300 ms (in the simulation: 33 ms; the work is pricing, tax and a few store writes) |
| `POST /checkout/{id}/pay` latency | p99 under 3 s outside a processor brownout (the processor's own latency dominates) |
| correctness | 0 double orders, 0 oversold units, 0 authorizations left open, 0 lost order events, measured by an auditor at the end of every run |
| availability | 99.95% of checkouts answer something other than 5xx; checkout keeps working when the primary processor browns out |
| flash sale | 10,000 units, 200,000 shoppers in the first minutes, oversold 0, no 5xx storm |
| data | orders kept for years (about 1.9 TB a year with 3 replicas at 1x), saga log 30 days, carts 30 days |

## Architecture

![Architecture](docs/architecture.png)

```mermaid
flowchart LR
  subgraph Clients
    G[Guest: X-Guest-Id]
    U[Signed in: X-User-Id, Idempotency-Key]
  end
  subgraph Edge
    API[HTTP API: request id, logs, /metrics, slots]
    WR[Waiting room: flash sale, simulation only]
    DG[Degrader: recommendations off above 70% slots]
  end
  subgraph Services["Stateless services"]
    O[Checkout orchestrator: saga]
    C[Carts]
    P[Pricing: promotions, tax]
    PG[Payment gateway: timeout, status query, fence, breaker]
    R[Recommendations]
  end
  subgraph Stores["Partitioned stores"]
    CK[(Cart KV: cart:u:userId)]
    SL[(Saga log: chk:userId.key)]
    INV[(Inventory: stock:sku:warehouse:bucket)]
    OR[(Orders + outbox: order:orderId)]
    IX[(Order index: uorders:userId)]
    PR[(Per-user limits: promo:code:user, limit:sku:user)]
  end
  PA[Processor A]
  PB[Processor B]
  BUS[[Event bus, at least once]]
  F[Fulfilment: inbox, ship, capture]
  G --> API
  U --> API
  API --> WR
  WR -- admitted --> O
  API --> O
  API --> C
  API --> DG
  DG --> R
  O --> SL
  O --> C
  O --> P
  O --> INV
  O --> PR
  O --> PG
  O --> OR
  C --> CK
  C -- CartAbandoned --> BUS
  PG --> PA
  PG -.fallback.-> PB
  OR -- relay --> BUS
  BUS --> F
  BUS --> IX
  F -- capture --> PG
```

### High-level design

| service | owns | talks to | scales by |
|---|---|---|---|
| HTTP API (edge) | nothing: request id, identity headers, slots (503 when full), a 1 s availability cache for the product page | all services | instances |
| Carts | `cart:u:{userId}` and `cart:g:{guestId}`, merge markers | cart KV | user id partitions |
| Pricing | catalog (versioned prices), promotions, tax tables | nothing (the orchestrator holds the per-user uses) | instances (pure CPU) |
| Inventory | `stock:{sku}:{warehouse}:b{bucket}` with holds | inventory store | sku + warehouse (+ bucket) partitions |
| Checkout orchestrator | the saga log `chk:{userId}.{idempotencyKey}` | carts, pricing, inventory, per-user limits, payment gateway, orders | partitions of the saga log, stateless instances |
| Payment gateway | nothing durable: breaker state per processor, voids and captures it is still retrying | processors A and B | instances; processor accounts |
| Orders | `order:{orderId}` and its outbox rows | relay, bus | order id partitions |
| Fulfilment | shipments, the inbox of seen event ids | gateway (capture) | consumers per partition |
| Order index | `uorders:{userId}` (a read model) | fed by events | user id partitions |
| Waiting room, degrader | admission tickets, the current level | edge | in front of the hot SKU only (the waiting room runs in the flash-sale simulation, `src/waitingroom.js`; the HTTP server of this lesson has none) |

Every service except the stores is stateless: any instance serves any
request, and the saga can be resumed by any instance from its log (see
[stateless-services](../../scalability/stateless-services/)).

### API design

The full list is in [API](#api). The two calls that matter:

```
POST /checkout                      X-User-Id, Idempotency-Key (8 to 64 chars)
{ "address": {"region":"NY","zip":"10001"}, "shippingOption":"standard",
  "promoCodes":["SAVE10"], "acceptedTotalCents": 7805 (optional) }
-> 201 { checkoutId, orderId, state:"reserved", expiresAt, totalCents, subtotalCents,
         discountCents, shippingCents, taxCents, promoCodes, shipments:[{wh, lines, amountCents, etaDays}] }
-> 200 the same body with "replay": true   (same key, same body)
-> 409 PRICE_CHANGED {totalCents, lines}   (send acceptedTotalCents with a new key)
-> 409 OUT_OF_STOCK | PURCHASE_LIMIT | EMPTY_CART (this attempt is over: a new key for the next one)
-> 409 IN_PROGRESS                         (the first call still runs)
-> 410 CHECKOUT_EXPIRED                    (this key's checkout expired or was cancelled)
-> 422 IDEMPOTENCY_MISMATCH                (same key, different body)
-> 503 SHED | BUSY | CRASHED               (Retry-After: 1; retry with the same key)

POST /checkout/{checkoutId}/pay     X-User-Id
{ "card": "ok" | "declined" }       (test cards)
-> 200 { orderId, state:"confirmed", provider, shipments, ... } (again: same order, "replay": true)
-> 402 DECLINED, 410 CHECKOUT_EXPIRED,
-> 409 IN_PROGRESS | PROMO_LIMIT | OUT_OF_STOCK | PURCHASE_LIMIT
-> 503 SHED | CRASHED                      (Retry-After: 1; the same call again, or poll the checkout)
-> 503 PAYMENT_UNAVAILABLE                 (nothing is held)
-> 503 PAYMENT_UNKNOWN                     (being voided by key in the background)
```

A 503 **with** `Retry-After` is worth sending again. A pay that failed
(402, 409 other than `IN_PROGRESS`, 503 without `Retry-After`) is final:
its holds are given back and the same call only repeats the answer, so
the client starts a new checkout with a new key. `PROMO_LIMIT` comes from
pay because the use is held there; start only prices the code.
`OUT_OF_STOCK` and `PURCHASE_LIMIT` at pay need a hold that ran out
while the card was being authorized. `BUSY` and `CRASHED` come from the
simulation and the tests: the server of this lesson sets no queue limit
and injects no crashes (a `SHED` it does answer, when its slots are
full).

Design choices: the **client creates the idempotency key** (one per
checkout attempt, kept across retries and double clicks), the order id
is assigned at `POST /checkout` so a retried pay can never mint a second
one, `orderId` comes back in the start and pay answers so the client can send it as
`X-Last-Order-Id` for read-your-writes, and every error has a stable
`error` code the client switches on.

### Data model

| table (key-value) | key | partitioned by | value | indexes and notes |
|---|---|---|---|---|
| carts | `cart:u:{userId}`, `cart:g:{guestId}` | user id (guest id) | cart `id`, `lines` `[{sku, qty, shownCents, priceVersion, addedAt}]`, `mergedGuests` (guest carts merged in: id and what was taken), `checkedOut` (checkouts already cleared) | every change is one atomic update; the abandoned-cart sweep reads an in-memory index of last changes; a 30-day TTL belongs in production (this lesson keeps carts for as long as it runs) |
| saga log | `chk:{userId}.{idempotencyKey}` | the whole key | state (`starting`, `reserved`, `paying`, `done` (the pay answer calls it `confirmed`), `failed`, `expired`, `cancelled`), `claim` (who owns it), request fingerprint, steps done, holds, pricing, auth, result | the idempotency record and the saga state are one row; in-memory indexes of open (`paying`) sagas and an expiry queue stand in for a secondary index on `state, expiresAt`; deleting rows after 30 days is left to production |
| inventory | `stock:{sku}:{warehouse}:b{bucket}` | the whole key (16 buckets of a hot SKU land on 16 partitions) | `initial`, `available`, `committed`, `holds {holdKey: {qty, exp}}`, `done {holdKey: committed, released or expired}` | `available` + held + `committed` = `initial` after every write; expired holds are dropped on the next write and by the sweeper; `done` makes a repeated commit or release harmless and grows by one entry per hold, so a real store trims entries older than the longest retry |
| promo uses | `promo:{code}:{userId}` | the whole key | `used`, `holds {checkoutId}` | one atomic update holds a use; the order commits it |
| purchase limits | `limit:{sku}:{userId}` | the whole key | `{checkoutId: {qty, exp}}`, `exp: null` once bought | only for products with a limit; held with the stock (same TTL), bought with the stock commit |
| orders | `order:{orderId}` | order id | user, lines, shipments, totals, auth, status per shipment | written together with outbox row `outbox:{eventId}` in one atomic write to the same partition |
| order index | `uorders:{userId}` | user id | list of order ids, newest last | a read model fed by `OrderCreated` (eventually consistent) |
| inbox | event id, per consumer | consumer | none | dedupes at-least-once delivery (a set in this lesson; a table written with the consumer's own update in production) |
| processors | (theirs) authorizations by idempotency key | | | `status(key)`, `void(key)` leaves a tombstone |

In a relational design the same tables become `orders (order_id PK,
user_id, created_at)` with an index on `(user_id, created_at DESC)` for
"my orders", `stock (sku, warehouse_id, bucket) PK`, `holds
(checkout_id, sku, warehouse_id, qty, expires_at)` with an index on
`expires_at` for the sweeper, and `checkouts (user_id, idempotency_key)
UNIQUE` as the saga log.

## How it works

![Algorithms](docs/algorithms.png)

### Deep dive 1: the checkout saga, idempotency and the outbox

`src/checkout.js` runs two lists of steps, each with its compensation:

| step | does | idempotent by | compensation |
|---|---|---|---|
| `load_cart` | reads the cart, takes its lines | (read) | |
| `validate` | reads every line's current price from the catalog and notes which ones changed | (pure) | |
| `price` | promotions (best combination), shipping, tax per line; 409 if a price changed and the client has not accepted the new total | (pure) | |
| `reserve_stock` | the user's purchase limit, then holds in every warehouse of the plan, both with a TTL | hold key = checkout id (plus the attempt, when a start is repeated) | `release_stock` |
| `hold_promos` | holds a per-user use | checkout id | `release_promo` |
| `authorize` | holds the money on the card | key `{checkoutId}:auth@{processor}` | `void_auth` (by the same key) |
| `commit_stock` | turns holds into sold units | checkout id (`replay` on a repeat) | `uncommit_stock` |
| `create_order` | **the pivot**: the order and its `OrderCreated` event in one atomic write | order id fixed at start | (none: forward only) |
| `commit_promos`, `clear_cart` | | checkout id | (retried until they succeed) |

The first four run in `POST /checkout`; the rest in `POST
/checkout/{id}/pay`. Address, shipping option and the format of the codes
are checked before the saga starts (400, nothing is logged). The saga log
is written when a start begins and ends, when a pay claims the saga,
after `authorize`, after `create_order` and at the end; `hold_promos`,
`commit_stock`, `commit_promos` and `clear_cart` leave no line of their
own. A failure **before** the pivot runs the compensations of the steps
already done in reverse; a failure **after** it is retried forward,
because the order exists. That includes a failing log write: once the
order is written, no error may turn the saga around.

Idempotency is layered: the client's `Idempotency-Key` names the saga
(`chk:{userId}.{key}`), so a resent start or pay returns the stored
result, or `IN_PROGRESS` while the first call still runs; a different
body under the same key is a 422. Two outcomes of a start are not
results: a `BUSY` store, and an orchestrator that died (no write for 30
s). Storing "try again" as the answer would refuse the key for ever, so
the next call with it starts the checkout over, with new hold keys. Every
step has its own key at the service it calls, so a step retried after a
crash does not hold twice, authorize twice or capture twice.

`recover()` runs from a background sweeper: a saga stuck in `paying` for
30 s (its orchestrator died, the client saw a 503 `CRASHED`) is finished:
pushed forward if its order exists, compensated if not. The log does not
say what happened after its last line, so recovery undoes everything
that **may** have happened: it returns the stock whether it was held or
committed, gives back every once-per-customer code of the order, and
voids every key the gateway may have used when no authorization was
logged. Undoing a step that never ran changes nothing.

A silent orchestrator may be slow instead of dead (a long pause, a
processor that takes 35 s). Two guards keep it from finishing a checkout
that recovery has given up. Whoever takes a saga over raises its `claim`
number, and a log write with an older number is refused; and recovery
asks for the order with a write that leaves a tombstone if there is none,
so the order id can no longer be used. The slow orchestrator finds out at
its next write and undoes its own steps. Without them the order would
ship after its payment was voided. An instance also skips the sagas it is
still working on, so an outage of the processor does not start a new void
loop at every sweep. A second sweeper expires `reserved` sagas whose hold
TTL passed (`reservation_expiries_total`).

The order write and its event are the classic dual write. With the
**outbox**, `create_order` writes `order:{id}` and the event in one
atomic update; a relay publishes pending events (at least once), and
each consumer keeps an **inbox** of event ids so a duplicate delivery
does not ship twice.

### Deep dive 2: inventory reservations, warehouses and the hot SKU

`src/inventory.js` keeps, per `sku + warehouse + bucket`, the units
available, the committed units and a map of holds with their expiry. A
reservation is **one atomic update per bucket** that checks
availability and adds the hold together, so two shoppers cannot both
take the last unit; the naive version (read the counter at start, then
read and write it again at pay) is kept to measure the oversell.

* **TTL**: a hold expires 15 minutes after the start (60 s in the flash
  sale); an expired hold is dropped on the next write to that bucket and
  by the sweeper, so abandoned checkouts give their stock back.
* **Soft hold, hard commit**: the hold only reserves; `commit_stock`
  makes it sold when the card is authorized. A commit after the hold
  expired still succeeds if the stock is there (`late`), otherwise the
  saga compensates. A commit is all or nothing over the lines: if one is
  gone or its partition answers `BUSY`, the others are given back.
* **Purchase limit**: "one per customer" is a count per user, not per
  cart. `limit:{sku}:{userId}` lists the units each of the user's
  checkouts holds or has bought, and is checked and written in one atomic
  update before the stock is held, so a second key does not get a second
  sneaker (409 `PURCHASE_LIMIT`). An unpaid checkout gives its unit back
  when it is cancelled, fails or expires.
* **Warehouses and split shipments**: the planner takes the warehouse
  nearest the address that has the **whole** order; only when none has,
  it splits, taking each line from the nearest warehouses that have it.
  Each shipment has its own amount and ETA, and the authorization covers
  the whole order. Each shipment captures its
  share when it ships (capture key `cap:{orderId}:{warehouse}`).
* **Buckets**: a hot SKU's stock is split into 16 buckets on 16
  partitions. A checkout picks a bucket by hashing the checkout id and,
  if that bucket is empty, **probes the others** before saying
  `OUT_OF_STOCK` (without probing, a shopper is told "sold out" while
  other buckets still have units). The units of one line come from one
  bucket, never pieced together from several.
* **Waiting room** (in the flash-sale simulation; the HTTP server has
  none): the edge admits shoppers only while
  `sold + active checkouts < units`. Everyone who arrives in the
  first 10 s gets a random place (a lottery, so the bots' 200 ms head
  start buys nothing); later arrivals queue in order; one place per
  device. The product page reads availability through a 1 s cache, so
  200,000 refreshing shoppers cost one read a second.

### Deep dive 3: payments when the processor misbehaves

`src/payments.js` has two fake processors that keep authorizations by
idempotency key, and a gateway with these rules:

1. Every call has a 2 s timeout.
2. After a timeout the gateway **asks for the status** of the key before
   doing anything else. Authorized means done (the response was lost).
   Not found means the request was lost, or is still on its way: the
   gateway **fences** the key at that processor (a void by key leaves a
   tombstone, so the request cannot authorize later) and only when the
   processor has answered that void does it try the second processor.
3. Still unknown (the status endpoint is down too, or the fence got no
   answer in two tries): give up with 503 `PAYMENT_UNKNOWN`, and go on
   voiding by key in the background until the processor answers, so a
   late authorization leaves no hold. The customer hears before the void
   is through: while the processor is down, a hold may still be there.
   The retry lives in the gateway's memory; a production gateway writes
   the key down first, so that a restart goes on voiding.
4. A fast 503 means "definitely not done": go to the fallback.
5. A circuit breaker per processor (opens at 50% failures over the last
   20 calls, once it has seen at least 10; half-opens after 10 s) sends
   new checkouts straight to the fallback while the primary is failing.
   Half-open lets one probe through, and only the probe decides: the
   answers of calls sent before the breaker opened arrive for seconds
   afterwards and would close it again at once.

Retrying blind after a timeout is how a customer ends up with two holds
on the card. Authorize now and capture on shipment is how card payments
usually work for physical goods: what never ships is never captured, and
a production shop voids that part (this lesson ships every order, so it
voids only checkouts that made none).

When the processor browns out, payment calls hold their slots for
seconds and the slot pool fills. The degrader (`src/degrade.js`) watches
slot utilization: from 70% it switches recommendations off; it switches
them back on at the first reading of 50% or less, at the earliest 10 s
after the last reading of 70% or more. Checkout keeps the slots; the page
shows a static list instead of recommendations.

### Deep dive 4: carts and pricing

* **Merge on login** (`src/cart.js`): the guest cart's lines are added
  to the user's cart; a line's quantity is the sum, capped at 10 per line
  and at the product's purchase limit (the flash sneaker: 1). The merge
  writes the guest **cart's** id and what it took into `mergedGuests` in
  the same atomic update, so a login sent twice merges once, and an item
  added to the guest cart in the meantime is still merged. The marker is
  not the guest id: a browser keeps that after signing out, and its next
  guest cart has to be merged too.
* **Writes** are atomic updates on the cart key, so two devices adding at
  once both land.
* **Price shown against price charged**: each line remembers the price it
  was shown at. The checkout prices the cart again; if a price changed it
  answers 409 `PRICE_CHANGED` with the new total, and the client confirms
  by starting again with `acceptedTotalCents`.
* **Promotions** (`src/promotions.js`): each promotion has a group (at
  most one per group: two order-level discounts do not stack), an
  optional `exclusive` flag (applies alone), a minimum subtotal and a
  per-user limit. The order of application is fixed (item-level, then
  percent, then fixed, then shipping). The engine tries every valid
  combination (2^n, n is a handful) and keeps the largest discount
  before tax; greedy (the largest alone first) can miss it.
* **Tax** (`src/tax.js`): an order discount is spread over the lines by
  largest remainder (the parts always add up to the discount), and each
  line's tax is rounded half up; refunds and partial shipments then work
  per line.
* **Abandonment**: a cart idle for 30 minutes emits one `CartAbandoned`
  event (again only after it changes).

## Worked examples

Each example runs the real services on a virtual clock and is checked
against `tests/regression/golden/`. `make run-all` prints all of them.

### 1. Carts (`cart.json`)

```
merge on login: sku-socks guest 3 + user 9 -> 10 (capped at 10 per line)
merge on login: sku-flash guest 1 + user 1 -> 1 (capped at the purchase limit (1))
merged cart: sku-socks x10, sku-flash x1, sku-tee x1, sku-lamp x1
login sent twice, merge marker off: 2 merges, mug qty 5 (expected 3)
login sent twice, merge marker on : 1 merges, mug qty 3 (expected 3)
two devices add at once, read then write: cart has sku-bottle
two devices add at once, atomic update  : cart has sku-cap, sku-bottle
tee $19.99 -> $24.99 while in the cart, re-validation off: first answer reserved, charged $45.97 ($10.00 under the current price)
tee $19.99 -> $24.99 while in the cart, re-validation on : first answer PRICE_CHANGED, charged $55.97 ($0.00 under the current price)
abandonment sweeps at 31, 32, 62 min: 1, 0, 1 CartAbandoned events
```

The stale-price anomaly is the consistency choice of the cart: the cart
is a cache of what the shopper saw, and only the checkout reads the
catalog with authority.

### 2. Pricing: promotions and tax (`pricing.json`)

```
cart sku-socks x2, sku-lamp x1, sku-tee x1; entered SAVE10, TAKE15, FREESHIP; candidates FREESHIP, SAVE10, SOCKS-BOGO, TAKE15
best combination (15 tried, 9 valid): FREESHIP + SAVE10 + SOCKS-BOGO = $23.28 off
greedy (largest alone first): TAKE15 + FREESHIP = $20.99 off
exclusive VIP20 against SAVE10, TAKE15, FREESHIP on 3 sneakers: VIP20 = $53.40 off
order to NY: subtotal $100.99, item discounts $8.00, order discount $9.29, shipping $0.00, tax $7.43, total $91.13
10% off ($5.99) spread over 3 lines: largest remainder allocates $5.99, floor allocates $5.97 (2 cents vanish)
WELCOME5 (once per user) in two checkouts at once, check then increment: 2 orders got it, 0 refused, uses recorded 2
WELCOME5 (once per user) in two checkouts at once, atomic hold         : 1 orders got it, 1 refused, uses recorded 1
```

Greedy takes TAKE15 ($15 off) first and adds FREESHIP. It can then add
neither the automatic socks promotion (its $8 would drop the subtotal
under TAKE15's $100 minimum) nor SAVE10 (the same group as TAKE15). The
best combination drops TAKE15: the socks promotion, 10% off the rest and
free shipping save $2.29 more.

### 3. The checkout saga, one piece missing at a time (`checkout.json`)

```
idempotency off: retried pay -> a second order; double click -> order + order; 4 orders for 2 buyers
idempotency on : retried pay -> replay of the first order; double click -> order + IN_PROGRESS; 2 orders for 2 buyers
5 shoppers, 2 lamps, check then decrement: 5 starts accepted, 5 orders, oversold 3, counter says 1 left
5 shoppers, 2 lamps, atomic holds        : 2 starts accepted, 2 orders, oversold 0, counter says 0 left
8 shoppers hold all 80 sneakers and leave, TTL none  : after 20 min 0 available, next shopper OUT_OF_STOCK
8 shoppers hold all 80 sneakers and leave, TTL 15 min: after 20 min 80 available, next shopper reserved
orchestrator dies after authorize, compensation off: client saw CRASHED, saga failed, open authorizations 1, caps still held 2
orchestrator dies after authorize, compensation on : client saw CRASHED, saga failed, open authorizations 0, caps still held 0
order service dies after the order write, outbox off: events published 0, shipped 0, captured 0, open authorizations 1
order service dies after the order write, outbox on : events published 1, shipped 1, captured 1, open authorizations 0
split shipment, 6 lamps + 2 socks to NY express: w-east (sku-lamp x3, sku-socks x2) $241.53 in 1 d + w-central (sku-lamp x3) $224.43 in 2 d; captured $465.96 of $465.96 in 2 captures
```

The naive counter even ends at 1 after selling 5 of 2: the
read-then-write at pay lost updates as well as overselling.

### 4. Payment processors (`payments.json`)

```
response lost at A, blind retry at B                             authorized at B   2200 ms, holds left 2 ($100.00)
response lost at A, status query                                 authorized at A   2150 ms, holds left 1 ($50.00)
request lost at A, status query, fence, B                        authorized at B   2500 ms, holds left 1 ($50.00)
A answers 503, fallback to B                                     authorized at B    220 ms, holds left 1 ($50.00)
response lost at A and its status endpoint down: void by key     PAYMENT_UNKNOWN   6100 ms, holds left 0 ($0.00)
A times out, no fallback, no void: hold left behind              PAYMENT_UNKNOWN   4000 ms, holds left 1 ($50.00)
A fails every call, breaker off: 40 of 40 authorizations tried A first, last ten took 220 ms
A fails every call, breaker on : 10 of 40 authorizations tried A first, last ten took 200 ms
```

"Holds left 1" is the one correct hold of a successful authorization;
"2" is a customer charged twice; a `PAYMENT_UNKNOWN` with a hold left is
money held on a card with no order.

### 5. Partitioning, rebalancing, read-your-writes (`partitioning.json`)

```
keys: carts cart:u:{userId}; orders order:{orderId}; inventory stock:{sku}:{warehouse}:b{bucket}; index uorders:{userId}; sagas chk:{userId}.{idempotencyKey}
8 -> 9 partitions, 100,000 carts: ring moves 10.68%, hash mod N 88.92%
rebalance without copy: 12.39% of keys moved, 87.62% of carts still found
rebalance with copy   : 12.39% of keys moved, 100% of carts still found
50,000 orders by order id on 8 partitions: busiest 1.22x the mean
hot SKU: one key on 1 partition, 16 buckets on 16 partitions
"my orders" right after paying: 0 orders (index); with X-Last-Order-Id 1 (index+primary); 1 s later 1 (index)
```

### 6. The naive flash sale at a tenth of the size (`flash_naive.json`)

```
1 counter, check at start, read-then-write at pay 2,466 sold of 1,000 (oversold 1,466), checkout p99 542.37 ms, bots got 39.94%
16 buckets, atomic holds                         999 sold of 1,000 (oversold 0), checkout p99 382.94 ms, bots got 58.26%
```

Atomic holds fix the oversell, not the fairness: without a waiting room
the bots, who arrive in the first 200 ms, take most of the units (see
the full-size flash sale in [Load test](#5-load-test)).

### 7. Capacity (`capacity.json`)

```
  1x: 500,000 orders/day, peak 34.7 orders/s, 708 store ops/s on 4 partitions, 3 instances, 39.9 payment TPS over 2 accounts, orders 1,916.3 GB/year, flash: 30,000 hot-SKU ops/s -> 16 buckets (or 1 behind a waiting room)
 10x: 5,000,000 orders/day, peak 347.2 orders/s, 7,083 store ops/s on 4 partitions, 4 instances, 399.3 payment TPS over 3 accounts, orders 19,162.5 GB/year, flash: 300,000 hot-SKU ops/s -> 256 buckets (or 4 behind a waiting room)
100x: 50,000,000 orders/day, peak 3,472.2 orders/s, 70,833 store ops/s on 16 partitions, 38 instances, 3,993.1 payment TPS over 15 accounts, orders 191,625 GB/year, flash: 3,000,000 hot-SKU ops/s -> 2048 buckets (or 32 behind a waiting room)
```

## Real-world examples

Kept to what the companies have described publicly; details change.

* **Amazon** used the shopping cart as the motivating example of the
  Dynamo paper (2007): "add to cart" must always succeed, so the cart is
  stored by key in a highly available store and conflicting versions are
  merged, accepting that a deleted item can come back. This lesson's cart
  makes the other choice (atomic updates on one partition per user) and
  merges only on login.
* **Stripe** documents idempotency keys on its API (retry a POST with
  the same key, get the same result) and separate authorization and
  capture for card payments, which is the shape the payment gateway here
  follows. Other processors (Adyen, Braintree) offer a merchant reference
  or idempotency header and auth/capture too.
* **Shopify** has described handling flash sales with a checkout queue
  (a waiting room that throttles entry to checkout) and with inventory
  reservations; high-demand launches elsewhere often use hosted waiting
  rooms (for example Queue-it) or a draw: **Nike's SNKRS** app sells
  some launches by random draw, which is the lottery idea taken further.
* The **saga** comes from Garcia-Molina and Salem's 1987 paper for long
  transactions; microservice shops (described by Chris Richardson's
  microservices.io and by many engineering blogs) use orchestrated sagas
  with an outbox for exactly this order flow.
* Card schemes generally expect a merchant to capture when goods ship
  and to release an authorization that will not be used; an
  authorization expires after some days on its own, which is too late
  for the customer whose limit it holds.

## Trade-offs

| choice | gain | cost |
|---|---|---|
| orchestrated saga (one orchestrator, a log) over choreography (services react to events) | one place that knows the state, easy recovery and audit | the orchestrator is a dependency of every checkout; its log is a hot write path |
| hold at start, commit at pay | the shopper is told "sold out" before paying, not after (the exception: the hold runs out while the card is being authorized, and the stock goes to someone else) | stock is locked by people who leave (the TTL bounds it) and the shown availability is lower than on-hand |
| reservation TTL 15 min (60 s in a flash sale) | abandoned holds come back | too short and slow payers lose their hold (commit then succeeds only if stock is left, `late`) |
| authorize then capture per shipment | the card pays only for what ships; partial shipments are natural | an authorization can expire before a back-ordered item ships (re-authorize) |
| status query before retry, fence, then fallback | no double authorization | slower failover (the payments table: 2,150 to 2,500 ms instead of 220 ms for a clean 503) |
| re-price at checkout, 409 on change | the customer pays the price of now and is told | one extra round trip for a few shoppers (452 of 6,448 orders in the naive day would have been stale) |
| best-combination promotions | the customer gets the largest allowed discount (before tax, so where shipping is taxed differently another combination can end a few cents lower) | 2^n evaluations; fine for a handful of codes, needs pruning for dozens |
| buckets for the hot SKU | the hot partition becomes 16 | a checkout may probe several buckets near the end; "available" is a sum |
| waiting room | fairness (bots get their share) and no 5xx storm | the sale sells out more slowly (99% sold at 99 s instead of 75 s) and needs its own service |
| read-your-writes via the client's last order id | fresh "my orders" without reading the primary for everyone | one extra primary read for fresh writers only |

## Back-of-the-envelope

At 1x (500,000 orders a day):

* average 5.8 orders/s; the busiest hour runs at 6x, about **35 orders/s**
  and **49 checkout starts/s** (1.4 starts per order: some fail or are
  abandoned);
* each start is planned at 6 store operations and each order at 12 more
  (cart, saga log, holds, limits, order + outbox, index, cart clear):
  **about 700 store operations/s at peak**, which one partition could
  serve; the plan still uses 4 partitions per store for headroom and
  zone failure;
* payments: planned at 1.15 authorizations per order (retries, fallbacks): **40
  TPS**, under one processor account's rate limit (planned at 300 TPS),
  2 accounts for redundancy;
* storage: an order is about 2 KB plus 3 events of 500 B; with 3
  replicas that is **about 1.9 TB a year**; the saga log (3 KB, kept 30
  days) is 189 GB, carts 180 GB;
* a flash sale: 200,000 shoppers arriving over about 10 s, each start
  touching the hot SKU 1.5 times: **30,000 operations/s on one SKU**.
  At a planned 2,000 operations/s per partition that needs 16 buckets; a
  waiting room that admits only enough people to sell out in a minute
  needs about 167 admissions/s and one bucket.

## Failure modes

* **Retried submit or double click**: without a key, two orders and two
  charges. The saga log keyed by `(user, Idempotency-Key)` replays.
* **Oversell**: check-then-decrement, or a read-then-write at pay, sells
  units that are gone. One atomic update per bucket.
* **Abandoned checkouts keep stock**: a hold without a TTL never comes
  back (2,247 units leaked in the normal day). TTL plus sweeper.
* **Crash between steps**: money held, stock held or already committed,
  a code used up, no order. `recover()` pushes forward if the order
  exists and otherwise undoes every step that may have run, also those
  the saga log does not show.
* **Slow, not dead**: recovery voids the payment while the orchestrator
  is still on its way to creating the order. A claim number on the saga
  log and a tombstone under the order id stop it.
* **"Try again" stored as the answer**: a start that met a busy
  partition, or whose orchestrator died, blocks its idempotency key for
  ever. Only final results are replayed; the rest starts over.
* **Order without its event**: the warehouses never ship and the
  authorization is never captured. Outbox in the same write.
* **Duplicate event**: shipped twice, captured twice. Inbox dedupe and
  capture keys.
* **Processor timeout**: a blind retry authorizes twice. Status query,
  fence, then retry or fallback; no answer to the fence means unknown,
  and unknown is voided.
* **Processor brownout**: slow payments hold the checkout slots and the
  rest of the site starves. Breaker, fallback, recommendations off.
* **Hot SKU**: one partition sheds most requests (61% of starts got 5xx
  with one counter). Buckets on different partitions, a waiting room.
* **Stale reads**: "my orders" misses the new order. Read-your-writes.
* **Price or promotion races**: a price change or a once-per-customer
  code used twice. Re-validation; atomic promo hold.
* **"One per customer" checked on the cart line only**: a second checkout
  with a new key buys a second one, or holds the whole stock. One atomic
  count per user and product.

## Going deeper: running it at scale

![Scaling](docs/scaling.png)

### 1. Scaling and partitioning

* **Orders by order id**: writes spread evenly (busiest partition 1.22x
  the mean over 50,000 orders on 8 partitions); "my orders" needs the
  index `uorders:{userId}`, a read model fed by events.
* **Carts, saga log and per-user limits have the user id in the key**:
  each cart, checkout and limit is one record on one partition, so its
  atomic update (merge, saga state, promo hold) needs no cross-partition
  transaction. The whole key is hashed, so two checkouts of one user may
  sit on different partitions; nothing here updates both at once.
* **Inventory by sku + warehouse (+ bucket)**: every warehouse's stock
  of a SKU is its own key; a hot SKU is split into 16 buckets on 16
  different partitions. That does not come by itself:
  `stock:sku-flash:w-central:b0` to `b15` hash to only 9 of the 16. The
  code adds a salt to a key until it lands on a free partition (`b2.1`,
  `b15.30`) and keeps the list of keys.
* **Routing and rebalancing** (`src/hash.js`, `src/store.js`): keys go to
  partitions on a consistent-hash ring with virtual nodes. Going from 8
  to 9 partitions moves 10.68% of 100,000 carts on the ring and 88.92%
  with `hash mod N`. `addPartitions` either copies the moved keys before
  switching (100% of carts still found) or switches first (87.62%
  found: the rest look like empty carts until the copy finishes).
* **Hot keys and skew**: each partition is a FIFO queue with a service
  time. In the flash-sale simulation the inventory partitions shed
  (`BUSY`) past 400 ms of queue; the normal day and the HTTP server set
  no limit. The per-partition counters give
  `store_hottest_partition_share`. The flash sale shows one counter at
  100% of the inventory load and 16 buckets at under 7% each.
* **Stateless instances** scale on CPU (pricing and promotions); slots
  per instance bound concurrency, and a full pool answers 503 `SHED`
  with `Retry-After`.

### 2. Consistency model

| data | model | why |
|---|---|---|
| stock holds and commits | strong, per bucket (atomic update on one partition) | oversell is the one error the business cannot accept |
| saga state, idempotency record | strong per checkout (one key) | a replay must see the first result |
| promo uses, purchase limits | strong per user and code (or product) | once-per-customer must mean once |
| cart | strong per user for writes; **the shown price is a cache** | the checkout re-reads prices; the anomaly (charging a stale price) is measured with re-validation off |
| order and its event | atomic together (outbox), delivered **at least once** | consumers dedupe by event id |
| "my orders" | **read-your-writes** over an eventually consistent index | the shopper sees their own order at once; others may lag |
| product page availability | eventual (1 s cache) | a crowd cannot overload the counters; the checkout decides |

The anomalies of the weaker choices are tests: a lost cart update
without an atomic write (`bug_cart_lost_update_without_version_check`),
a stale price charged (`bug_stale_cart_price_charged_without_revalidation`),
the new order missing from "my orders"
(`bug_my_orders_missing_new_order_without_read_your_writes`) and oversell
with check-then-decrement (`bug_check_then_decrement_oversells_under_concurrency`).

### 3. Failure handling

| failure | how it is detected | mitigation | test that proves it |
|---|---|---|---|
| client retries submit, double click | same `Idempotency-Key` found in the saga log | replay the stored result; `IN_PROGRESS` while running | `bug_retried_submit_without_idempotency_key_creates_two_orders`, integration "checkout: 201, replay ..." |
| concurrent buyers of the last units | (prevented) | availability check and hold in one atomic update | `bug_check_then_decrement_oversells_under_concurrency` |
| shopper abandons after the hold | hold `expiresAt` passed; `reservation_expiries_total` | TTL, lazy expiry on write, sweeper expires the saga | `bug_reservation_without_ttl_leaks_stock_on_abandoned_checkout` |
| orchestrator crashes during pay | client gets 503 `CRASHED`; saga idle in `paying` for 30 s | `recover()` goes forward if the order exists, else undoes every step that may have run (uncommit, void, release promotion, release stock) | `bug_failed_checkout_without_compensation_never_voids_authorization`, `bug_crash_between_log_writes_leaks_what_the_log_does_not_show`, `bug_recovery_forgets_the_retry_key_at_the_second_processor` |
| orchestrator crashes during start | saga idle in `starting` for 30 s | the next call with the same key starts over; the dead attempt's holds end with their TTL | `bug_crashed_start_blocks_its_key_for_ever` |
| orchestrator slow, taken for dead | its next log write finds a newer `claim`, or its order id fenced | it undoes its own steps; an instance never recovers a saga it is still running | `bug_slow_orchestrator_ships_an_order_recovery_has_voided`, `bug_recovery_starts_again_on_a_saga_it_is_already_finishing` |
| a partition answers `BUSY` | `store_rejected_total` | before the order: undo all lines, answer 503; a start with the same key begins again; undo steps and writes after the order are repeated until they succeed; recovery waits for the next pass | `bug_busy_start_is_replayed_for_ever`, `bug_partial_stock_commit_leaves_units_committed_without_an_order`, `bug_undo_of_a_partial_reservation_is_dropped`, `bug_order_written_but_log_write_busy_voids_the_payment`, `bug_recovery_takes_a_busy_order_store_for_no_order`, `bug_my_orders_loses_an_order_when_the_index_is_busy` |
| order service crashes after the order write | auditor: order without a published event; `outbox_pending_events` | outbox in the same atomic write, relay retries | `bug_order_and_event_dual_write_loses_event_on_crash` |
| event delivered twice | inbox has the event id; `events_duplicate_deliveries_total` | inbox dedupe; capture idempotent by key | `bug_duplicate_outbox_event_ships_order_twice` |
| processor response lost | 2 s timeout | status query by key before any retry | `bug_retry_after_payment_timeout_without_status_query_double_authorizes` |
| processor request lost or late | status: not found | fence the key (void tombstone); fall back only once the processor confirmed the fence | payments example 4, `bug_unanswered_fence_lets_two_processors_authorize` |
| processor status endpoint down too | status still unknown | 503 `PAYMENT_UNKNOWN`, void by key in the background until it is through | `bug_payment_unknown_without_void_leaves_hold_behind` |
| processor down or 503 | errors; breaker opens at 50% of the last 20 calls (at least 10) | fallback to B; breaker skips A for 10 s, then one probe decides | payments example 4 (breaker), integration "processor A fails every call", `bug_late_answer_closes_an_open_breaker` |
| processor brownout fills the slots | slot utilization > 70%; `degradation_level` | recommendations off, back on at 50% or less, at the earliest 10 s after the last reading of 70% | `bug_recommendations_starve_checkout_during_payment_brownout` |
| price changed while in the cart | shown price differs from the catalog | 409 `PRICE_CHANGED`, accepted total | `bug_stale_cart_price_charged_without_revalidation`, integration "a price change ..." |
| once-per-customer code used twice | (prevented) | atomic hold on `promo:{code}:{user}` | `bug_promo_per_user_limit_check_then_increment_allows_double_use` |
| second unit of a limited product under a new key | (prevented) | atomic count on `limit:{sku}:{user}`, 409 `PURCHASE_LIMIT` | `bug_purchase_limit_capped_only_the_cart_line` |
| login sent twice | the guest cart's id on the user's cart | merge once; the same browser's next guest cart is another cart | `bug_cart_merge_retried_login_doubles_quantities`, `bug_second_guest_cart_is_deleted_as_a_replay`, `bug_item_added_during_a_merge_is_lost`, `bug_item_added_after_an_interrupted_merge_is_lost` |
| two devices write the cart | (prevented) | atomic update | `bug_cart_lost_update_without_version_check` |
| hot SKU overloads a partition (simulation) | `store_rejected_total`, `store_hottest_partition_share` | 16 buckets on 16 partitions, probing | `bug_hot_sku_single_counter_sheds_checkouts`, `bug_bucket_empty_reports_sold_out_while_other_buckets_have_stock` |
| bots take a flash sale | bot share of sold units | waiting room lottery, one place per device (simulation); limit 1 per customer | `bug_flash_sale_without_waiting_room_lets_bots_take_most_units` |
| index lag after paying | (expected) | `X-Last-Order-Id` merges the primary read | `bug_my_orders_missing_new_order_without_read_your_writes` |
| resharding | keys moved | ring + copy before switching | `bug_modulo_partitioning_moves_most_carts_on_resize` |
| overload | no free slot | 503 `SHED` + `Retry-After`; clients retry with the same key | normal day load test (`shed`), HTTP load run |
| a hostile request (a target that is not a URL, `"region": "constructor"`, a 70 KB body) | (prevented) | checked before the saga starts, own keys only; 400 or 413, and a call that throws gives its slot back | integration "no single request stops the server ..." |

The other bug regressions are `bug_greedy_promotion_picks_worse_combination`,
`bug_discount_allocation_floor_loses_cents` and
`bug_every_abandonment_of_a_cart_has_the_same_event_id`.

### 4. Observability

`GET /metrics` (Prometheus text format, `src/metrics.js`,
`src/observability.js`):

| metric | type | what for |
|---|---|---|
| `http_requests_total{route,status}`, `http_request_duration_seconds{route}` | counter, histogram | traffic, errors, latency per route |
| `checkout_step_duration_seconds{step}` | histogram (p50/p95/p99) | which dependency is slow |
| `checkout_funnel_total{stage}` | counter | cart (items added, so one shopper can count more than once), started, validated, reserved, pay_started, authorized, ordered: the conversion funnel |
| `checkout_results_total{result}` | counter | every start and pay answer: `started`, `ordered`, `replayed` or the error code (`DECLINED`, `OUT_OF_STOCK`, ...) |
| `reservation_expiries_total`, `inventory_holds_expired_total` | counter | abandoned checkouts and their stock coming back |
| `checkout_compensations_total{action}` | counter | release_stock, release_promo, void_auth, uncommit_stock |
| `checkout_idempotent_replays_total`, `checkout_recovered_total` | counter | retries answered from the log; sagas finished by `recover()` |
| `payment_operations_total{provider,result}`, `payment_status_queries_total`, `payment_fallbacks_total` | counter | processor health, how often the safety paths run |
| `payment_open_authorizations` | gauge | holds neither captured nor voided yet |
| `inventory_oversold_units`, `inventory_held_units` | gauge | must be 0; stock locked in holds |
| `outbox_pending_events`, `events_published_total`, `events_duplicate_deliveries_total`, `orders_shipped_twice_total` | gauge, counter | the outbox and the consumers |
| `carts_abandoned_total` | counter | abandonment events |
| `degradation_level`, `recommendations_total{result}` | gauge, counter | what is switched off |
| `store_operations_total{store}`, `store_rejected_total{store}`, `store_hottest_partition_share{store}` | counter, gauge | partition load and skew |

Every request writes one JSON log line (`LOG=1`): time, level,
`requestId` (from `X-Request-Id` or generated, and echoed in the
answer), method, path, route, status, duration, and the `checkoutId` and
`orderId` when there are some. The saga (`order created`, `checkout
failed, compensating`), the gateway (`payment fallback`) and fulfilment
(`payment captured`) log with the same `requestId` and `orderId`, so one
order can be followed from the click to the capture. `capture refused` is
an error to look at by hand: the goods left and the money did not come.

SLIs, SLOs and alerts:

| SLI | SLO | page when |
|---|---|---|
| checkout success: orders / pay attempts, declines excluded | 99.5% over 30 days | the 1 h burn rate would spend 2% of the monthly budget |
| `POST /checkout` p99 | under 300 ms | over 300 ms for 10 min |
| `POST /checkout/{id}/pay` p99 | under 3 s | over 5 s for 10 min |
| oversold units | 0 | `inventory_oversold_units > 0` (at once) |
| shipped twice | 0 | `orders_shipped_twice_total` increases (at once) |
| authorizations left open | none older than the ship window | `payment_open_authorizations` grows for 30 min while orders do not |
| outbox lag | under 5 s | `outbox_pending_events > 1000` for 5 min |
| fallback and compensations | | ticket (not a page) when `payment_fallbacks_total` or `void_auth` compensations rise 5x above normal |
| hot partition | | ticket when `store_hottest_partition_share` stays above 0.3 |

### 5. Load test

`make load-test` runs (a) a deterministic simulation on a virtual clock
that drives the real services with a modelled workload, compared with
`tests/regression/golden/load_test.json`, and (b) a short real HTTP run.

**Normal day**: 25 shoppers/s for 600 s (then 300 s to finish), 65%
signed in, 45% leave the cart, 12% leave at the payment page, 3%
double-click pay, a price change every 20 s; processor A browns out from
200 to 320 s (20% responses lost, 10% requests lost, 10% errors, +1200
ms); the event bus delivers 1% twice; the order service dies after 0.2%
of its writes.

| design | orders | conv % | double orders | charged twice | oversold | units leaked | auths left open | events lost | shipped twice | stale price orders | 5xx % | recs served % | pay p50 ms | pay p99 ms |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| naive (no keys, check-then-decrement, blind retry) | 6,448 | 42.81 | 192 | 265 | 0 | 0 | 298 | 23 | 75 | 452 | 0.32 | 99.93 | 215.01 | 2,264.71 |
| saga + outbox + keys, holds without TTL, processor A only | 6,209 | 41.23 | 0 | 0 | 0 | 2,247 | 0 | 0 | 0 | 0 | 3.13 | 98.55 | 210.37 | 6,410.19 |
| + reservation TTL | 6,210 | 41.23 | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 3.3 | 98.39 | 210.7 | 7,067.77 |
| + graceful degradation (recommendations off) | 6,226 | 41.34 | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 1.08 | 81.47 | 213.04 | 6,465.8 |
| + processor B fallback (status query, fence, breaker) | 6,250 | 41.5 | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0.22 | 93.35 | 198.31 | 3,392.8 |

The naive design has fewer 5xx because it never waits: it retries
blindly, so it is fast and wrong (265 customers charged twice). A
normal day is too quiet for its read-then-write to oversell; the flash
sale is not. The pay p99 of several seconds is the brownout: a timeout
(2 s), then the status query and the fence. With processor A alone, slow
payments fill the slots; switching recommendations off gives the slots to
checkout and cuts the 5xx from 3.3% to 1.08%. The second processor
removes the cause: the breaker sends most of the brownout to B, the pay
p95 drops to 402 ms, and recommendations stay on most of the time.

Per step, last design (ms):

| step | count | p50 | p95 | p99 |
|---|---|---|---|---|
| load_cart | 8,716 | 0.85 | 0.85 | 0.85 |
| validate | 8,716 | 3 | 3 | 3 |
| price | 8,716 | 7.54 | 19.2 | 26.54 |
| reserve_stock | 7,228 | 0.85 | 0.9 | 0.9 |
| hold_promos | 6,342 | 0 | 0.85 | 0.85 |
| authorize | 6,342 | 195.14 | 405.73 | 3,392.63 |
| commit_stock | 6,250 | 0.85 | 0.9 | 0.9 |
| create_order | 6,234 | 1.7 | 1.7 | 1.7 |
| commit_promos | 6,250 | 0 | 0.85 | 0.85 |
| clear_cart | 6,250 | 0.85 | 0.85 | 0.85 |
| start | 8,716 | 13.95 | 25.6 | 32.94 |
| pay | 6,568 | 198.31 | 402.31 | 3,392.8 |

(`create_order` counts 16 fewer than orders: those orders were finished
by `recover()` after a crash.)

**Flash sale**: 10,000 units of one sneaker; 200,000 shoppers (190,000
people arriving over the first minutes, 2,000 bots with 5 accounts each
in the first 200 ms); hold TTL 60 s; one inventory partition serves an
operation in 0.25 ms and sheds past 400 ms of queue.

| design | sold | oversold | stuck in holds | 99% sold at s | units/s | start 5xx % | checkout p50 ms | checkout p99 ms | bots got % | hottest partition % | queue wait p50 s |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 1 counter, atomic holds | 9,932 | 0 | 0 | 89.34 | 111 | 60.73 | 597.05 | 1,020.1 | 2.35 | 100 | - |
| 16 buckets, atomic holds | 9,980 | 0 | 0 | 75.11 | 132 | 0 | 217.58 | 412.85 | 59.63 | 6.86 | - |
| 16 buckets + waiting room | 10,000 | 0 | 0 | 99.39 | 100 | 0 | 199.76 | 395.12 | 1.33 | 6.46 | 10.13 |
| 16 buckets + waiting room, holds without TTL | 9,176 | 0 | 824 | - | 116 | 0 | 199.43 | 396.38 | 1.34 | 6.51 | 9.19 |

Oversold is 0 in every design with atomic holds (the naive one oversold
1,466 of 1,000 at a tenth of the size). One counter sheds 61% of the
starts (a shed start may be sent again with the same key, and is counted
each time); bots get few units there mostly because their requests are shed
like everyone else's. Buckets remove the hot partition, and then the
bots, who arrive first, take 60% of the units. The waiting room's
lottery brings them back to their share (5% of the shoppers, 1.3% of the
units, because each device gets one place and each customer one unit),
at the cost of a slower sale. Without a hold TTL, 824 units stay locked
by shoppers who left, and 181,894 people are still waiting at the end.

**Real HTTP run** (machine-dependent; only correctness is checked): the
server on 127.0.0.1 port 0; 240 shoppers fill a guest cart, sign in,
start and pay (some double-click, some resend the start with the same
key, some leave, some use a declined card) while processor A loses 5% of
its responses and 3% of its requests and fails 5% of calls; then 600
shoppers rush 300 flash units; then everything ships and holds expire.

| shoppers | flash shoppers | requests | req/s | p50 ms | p99 ms | pay p99 ms | orders | flash sold / 300 | oversold | auths open | status queries | fallbacks | compensations |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 240 | 600 | 3,219 | 1,408 | 9.7 | 66.04 | 314.65 | 487 | 272 | 0 | 0 | 21 | 23 | 12 |

It checks: nothing oversold, one order per checkout however often it was
clicked, every authorization captured or voided, no event lost, no stock
left held, and `/metrics` agreeing with what the clients saw. Ten runs
in a row all passed (471 to 487 orders, p99 60 to 83 ms on a shared
4-core machine).

### 6. Capacity planning

From `src/capacity.js` (`capacity.json`). The per-checkout costs are
planning numbers, rounded up from what the normal-day simulation does:
its 8,716 starts and 6,250 orders cost about 103,000 store operations
where the plan counts 127,000 (6 per start and 12 per order), and 1.02
authorization calls per order (1.04 with the status queries) where it
counts 1.15. The plan also allows for 3 events per order; this lesson
publishes one, `OrderCreated`, and a full shop adds one when an order
ships and one when it is captured.

| scale | orders/day | peak orders/s | store ops/s | partitions per store | checkout instances (zone-safe) | payment TPS | processor accounts | events/s | orders GB/year (3 replicas) | saga log GB | flash ops/s on the hot SKU | buckets | buckets behind a room |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 1x | 500,000 | 34.7 | 708 | 4 | 3 | 39.9 | 2 | 104.2 | 1,916.3 | 189 | 30,000 | 16 | 1 |
| 10x | 5,000,000 | 347.2 | 7,083 | 4 | 4 | 399.3 | 3 | 1,041.7 | 19,162.5 | 1,890 | 300,000 | 256 | 4 |
| 100x | 50,000,000 | 3,472.2 | 70,833 | 16 | 38 | 3,993.1 | 15 | 10,416.7 | 191,625 | 18,900 | 3,000,000 | 2,048 | 32 |

### What changes at 10x and 100x

At **10x** (350 orders/s at peak):

* the stores are still small; the first limit is the **payment
  processor**: 400 TPS is above one account's planned 300 TPS, so spread
  over accounts (or merchant ids) and keep the second processor warm
  with real traffic (a fallback that never runs is a fallback that does
  not work);
* a 100,000-unit flash sale is 300,000 operations/s on one SKU: 256
  buckets, or better a waiting room, which keeps it at 4 buckets. The
  waiting room becomes its own service with its own capacity plan;
* the order index and the analytics consumers move off the request path
  entirely (they already are eventual).

At **100x** (3,500 orders/s, 50 million a day):

* **partition the saga log and orders across regions**: route a user to
  a home region (carts, saga log and promo uses by user id already make
  that possible); inventory stays per warehouse, and a warehouse's
  stock is owned by one region, so a hold is a call to that region;
* **orders are 190 TB a year**: keep recent orders hot, move old ones to
  cheaper storage, and serve "my orders" from the index with pagination;
* **the outbox relay** becomes change data capture on the order store's
  log (no polling), and the bus is partitioned by order id;
* **promotions** with dozens of stackable codes make 2^n too slow:
  prune with group rules first and cap the codes per order;
* **15 processor accounts** at 4,000 TPS: route by region and card
  network, with a per-account rate limiter in the gateway so a retry
  storm cannot exceed a processor's limits;
* **reconciliation**: at this volume some authorizations will end in
  `PAYMENT_UNKNOWN` every minute; a daily job matches the processor's
  settlement file against orders, captures and voids.

## API

All bodies are JSON. Identity is a header (`X-User-Id` or `X-Guest-Id`;
a real deployment derives it from the session). Every answer carries
`X-Request-Id`; a 503 worth sending again carries `Retry-After: 1`, a
final one (see [API design](#api-design)) does not. Errors are `{ "error":
CODE, "message": ..., ...details }`.

| method and path | headers | does | answers |
|---|---|---|---|
| `GET /health` | | liveness | 200 |
| `GET /metrics` | | Prometheus text | 200 |
| `GET /products` | | catalog with price and availability (1 s cache) | 200 |
| `GET /cart` | user or guest | the cart with shown and current prices | 200, 401 |
| `POST /cart/items` `{sku, qty}` | user or guest | add (qty 1 to 10) | 200, 400 `BAD_QTY`, 404 `UNKNOWN_SKU` |
| `PUT /cart/items/{sku}` `{qty}` | user or guest | set (0 removes) | 200, 400 `BAD_QTY`, 404 `NOT_IN_CART` |
| `POST /cart/merge` `{guestId}` | user | merge the guest cart once | 200, 400, 401 `SIGN_IN` |
| `POST /checkout` | user, `Idempotency-Key` | start: price, hold (a replay's `state` is where the checkout is now) | 201, 200 replay, 400, 409, 410, 422, 503 |
| `POST /checkout/{id}/pay` `{card}` | user | authorize, commit, order | 200, 400, 402, 404, 409, 410, 503 |
| `GET /checkout/{id}` | user | the saga state | 200, 404 |
| `POST /checkout/{id}/cancel` | user | release everything (only while `reserved`) | 200, 404 |
| `GET /orders/{orderId}` | user | the order (own orders only) | 200, 404 |
| `GET /orders` | user, optional `X-Last-Order-Id` | my orders (read-your-writes with the header; `missing: true` if the user has no such order) | 200 |
| `GET /recommendations` | | items, or a static list when degraded | 200, 503 |
| `PUT /admin/products/{sku}` `{priceCents}` | `X-Admin-Token` | change a price | 200, 403, 404 |
| `POST /admin/ship` | `X-Admin-Token` | ship everything pending (captures) | 200 |
| `POST /admin/faults` `{provider, lostResponse, lostRequest, error, slowMs}` | `X-Admin-Token` | inject processor faults (empty body: off) | 200, 400 |
| `POST /admin/degrade` `{level: 1, 0 or null}` | `X-Admin-Token` | force recommendations off, on, or automatic | 200 |
| `GET /admin/audit` | `X-Admin-Token` | invariants: oversold, open authorizations, held units, lost events | 200 |

## How to run

Node.js 22, no dependencies (`npm install` is not needed).

```bash
cd system-design/full-systems/ecommerce-checkout
make test          # unit, integration (real HTTP on port 0) and regression tests, about 30 s
make run-all       # every worked example, then a smoke check of the server on port 18145
make load-test     # the virtual-clock load test (normal day, flash sale) and a real HTTP run
make golden        # regenerate tests/regression/golden (only when a change is intended)
make run           # the service on http://127.0.0.1:18145 (Ctrl-C to stop)
```

`make run` reads `PORT` (18145), `HOST` (127.0.0.1), `ADMIN_TOKEN`
(`dev-admin-token` when unset or empty: set your own for anything but localhost),
`RESERVATION_TTL_MS` (15 minutes), `SHIP_DELAY_MS` (unset: ship with
`POST /admin/ship`), `INDEX_LAG_MS` (20) and `LOG=1` (JSON request logs
on stdout).

With `make run` running in another terminal:

```bash
B=http://127.0.0.1:18145
# A guest fills a cart, signs in, the carts merge
curl -s -X POST $B/cart/items -H 'X-Guest-Id: g-ann' -H 'content-type: application/json' -d '{"sku":"sku-socks","qty":2}'
curl -s -X POST $B/cart/items -H 'X-User-Id: ann' -H 'content-type: application/json' -d '{"sku":"sku-lamp","qty":1}'
curl -s -X POST $B/cart/merge -H 'X-User-Id: ann' -H 'content-type: application/json' -d '{"guestId":"g-ann"}'
#   {"merged":true,"replay":false,...,"cart":{"lines":[{"sku":"sku-lamp","qty":1,...},{"sku":"sku-socks","qty":2,...}],"version":2,...}}

# Start the checkout (201), then send exactly the same request again (200, the same checkout)
curl -s -X POST $B/checkout -H 'X-User-Id: ann' -H 'Idempotency-Key: ann-order-0001' \
  -H 'content-type: application/json' -d '{"address":{"region":"NY","zip":"10001"},"promoCodes":["SAVE10"]}'
#   {"checkoutId":"ann.ann-order-0001","orderId":"o-...","state":"reserved","expiresAt":"...","totalCents":7805,
#    "subtotalCents":8100,"discountCents":1530,"shippingCents":599,"taxCents":636,"promoCodes":["SAVE10","SOCKS-BOGO"],
#    "shipments":[{"wh":"w-east","lines":[{"sku":"sku-lamp","qty":1},{"sku":"sku-socks","qty":2}],"amountCents":7805,"etaDays":3}],...}

# Pay (twice: the second answer is the same order with "replay":true)
curl -s -X POST $B/checkout/ann.ann-order-0001/pay -H 'X-User-Id: ann' -H 'content-type: application/json' -d '{"card":"ok"}'
#   {"checkoutId":"ann.ann-order-0001","orderId":"o-...","state":"confirmed","totalCents":7805,"provider":"A",...}

# My orders, read-your-writes (by hand you are slower than the 20 ms the index
# lags; start the server with INDEX_LAG_MS=5000 to see "source":"index+primary")
curl -s $B/orders -H 'X-User-Id: ann' -H 'X-Last-Order-Id: o-...'
#   {"orders":["o-..."],"source":"index","missing":false}

# Break processor A and watch the fallback; switch recommendations off by hand; check the invariants
curl -s -X POST $B/admin/faults -H 'X-Admin-Token: dev-admin-token' -H 'content-type: application/json' -d '{"provider":"A","lostResponse":0.5}'
curl -s -X POST $B/admin/degrade -H 'X-Admin-Token: dev-admin-token' -H 'content-type: application/json' -d '{"level":1}'
curl -s -X POST $B/admin/ship -H 'X-Admin-Token: dev-admin-token'
curl -s $B/admin/audit -H 'X-Admin-Token: dev-admin-token'
curl -s $B/metrics | grep -E 'checkout_funnel_total|inventory_oversold_units|payment_fallbacks_total'
```

`make run-all` does the same smoke check by itself: it starts the
server on port 18145, waits for `GET /health`, adds to a cart, starts a
checkout (201), pays it (an order id), sends the start again with the
same key (the same checkout id), reads `GET /orders` (lists the order)
and `GET /metrics` (1 order in the funnel, 0 oversold), then stops the
server.

## Tests

```
tests/unit/services.test.js        store (atomic, versioned, BUSY), hash ring, inventory holds/TTL/buckets/split,
                                   carts (merge caps), promotions and tax, payments (status, fence, breaker),
                                   waiting room, degrader, capacity
tests/unit/checkout.test.js        the saga: start and pay, replays, IN_PROGRESS, mismatch, price change, decline,
                                   expiry, cancel, crash and recover(), compensations in reverse
tests/unit/simulation.test.js      small normal day and flash sale: deterministic, invariants hold
tests/integration/http.test.js     every route on a real server (port 0): errors (400/401/402/403/404/405/409/410/413/422/503),
                                   hostile requests, replays, price change, processor A failing over to B, both down,
                                   read-your-writes with index lag, /metrics, X-Request-Id, JSON logs from the click to
                                   the capture
tests/integration/load.test.js     a short real HTTP load run: no problems found
tests/regression/golden.test.js    every worked example and the load simulation against tests/regression/golden,
                                   plus the headline claims (0 invariant breaks in the final designs, flash oversold 0, ...)
tests/regression/bugs.test.js      one named test per bug (bug_retried_submit_without_idempotency_key_creates_two_orders,
                                   bug_check_then_decrement_oversells_under_concurrency, ...)
tests/regression/crash.test.js     one named test per crash window, busy store and slow orchestrator; each checks that no
                                   unit, money hold or code is left behind (bug_busy_start_is_replayed_for_ever, ...)
```

The unit and regression tests run on virtual clocks and seeded random
numbers; the integration tests run the server on real timers. No test
asserts wall-clock speed.

## Further reading

* Hector Garcia-Molina and Kenneth Salem, "Sagas" (SIGMOD 1987).
* Giuseppe DeCandia et al., "Dynamo: Amazon's Highly Available Key-value
  Store" (SOSP 2007): the shopping cart as the example.
* Pat Helland, "Life beyond Distributed Transactions: an Apostate's
  Opinion" (CIDR 2007): entities, idempotence and activities.
* Chris Richardson, microservices.io: the Saga and Transactional outbox
  patterns.
* Brandur Leach, "Implementing Stripe-like Idempotency Keys in Postgres"
  (2017), and Stripe's API documentation on idempotent requests and
  separate authorization and capture.
* Martin Kleppmann, "Designing Data-Intensive Applications", chapters 5
  to 9 (replication, partitioning, transactions, consistency).
* In this repo: [payment-system](../../payment-system/),
  [patterns/saga](../../patterns/saga/),
  [patterns/transactional-outbox](../../patterns/transactional-outbox/),
  [patterns/idempotency-keys](../../patterns/idempotency-keys/),
  [scalability/stateless-services](../../scalability/stateless-services/),
  [scalability/graceful-degradation](../../scalability/graceful-degradation/),
  [caching-layers/stampede-protection](../../caching-layers/stampede-protection/)
  and the [repository root](../../../).
