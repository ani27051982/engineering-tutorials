# Food delivery platform (Go)

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/go--system-design-full-systems-food-delivery.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/go.yml)

Author: Animesh Kumar Dubey

A customer opens an app at 8 PM, types "biryani", sees the restaurants that
are open, deliver to their address and can get food there in about 30
minutes, adds two plates and a raita, applies a coupon, pays, and then
watches a rider move across a map until the doorbell rings. Behind that
screen sit four businesses that must agree in real time: the customer, the
restaurant (which may reject the order, run out of a dish or have a tablet
that is switched off), the rider fleet (moving, going offline, sometimes
mid-delivery) and the payment gateway (which can be slow, decline, or
charge and then time out). All of it peaks at the same two hours every day.

This lesson designs a food-delivery platform like Zomato or Swiggy the way
a senior engineer would in a "design a food delivery app" interview, but
with working code: a geohash search with serviceability radius and open
hours, a menu cache that survives a viral restaurant, cart pricing with
taxes, distance and surge fees and coupons with atomic limits, an order
state machine driven by a saga over payment, restaurant acceptance and
rider assignment (with compensations and a transactional outbox), batched
rider dispatch solved as a minimum-cost assignment with order stacking,
learned ETAs with calibration error, long-poll tracking with rate limits,
priority load shedding, and city partitions with regional failover.
Discrete-event simulations run the real code through a dinner rush in one
city, and a real HTTP load test checks that no order is stuck, nobody is
charged twice and no coupon is used more than its limit.

There is no basic version of this system elsewhere in the repo. It builds
on several smaller lessons: [ride sharing](../../ride-sharing/) (rider
location and matching), [payment system](../../payment-system/)
(idempotent charges and refunds), [saga](../../patterns/saga/) and
[transactional outbox](../../patterns/transactional-outbox/) (the order
workflow), [search autocomplete](../../search-autocomplete/) (the search
box), [notification service](../../notification-service/) (order
updates) and [hot keys](../../caching-layers/hot-keys/) (the viral menu).

## The problem

A food-delivery order is a short, money-carrying workflow across parties
that fail independently, under a load that is spiky by design.

1. **An order is a distributed transaction without a distributed lock.**
   The customer pays, then the restaurant may reject, then no rider may be
   free. Each step talks to a different system, and each can fail after an
   earlier step already took money or stock. Every failure needs a defined
   undo (refund, release the portion, give the coupon back) and the undo
   itself must be safe to repeat.
2. **Scarce things are raced for.** A coupon limited to 1,000 uses, the
   last portion of a chef's special, a rider who is 400 m from three
   restaurants: many requests decide at the same moment, and
   "check, then write" gives the same thing away twice.
3. **Time is the product.** The promise ("30 min") is made before the
   kitchen has started. If the platform trusts what restaurants declare,
   riders wait at counters while food goes cold elsewhere. Matching riders
   one order at a time, the moment each arrives, is locally sensible and
   globally poor.
4. **Load is lumpy and local.** Dinner is several times the afternoon
   rate, a single restaurant can go viral, riders crowd into a few
   neighbourhoods, and a city launch must not disturb the cities already
   running.

## When to use it, and when not to

Use a design like this when:

* orders involve **three or more independent parties** (customer,
  merchant, courier, payment) and each step can fail after money moved;
* fulfilment is **local and time-boxed** (food, groceries in 10 to 30
  minutes, pharmacy, parcel same-day), so location indexes, dispatch and
  ETAs matter more than warehouse inventory;
* demand has **sharp daily peaks**, so caching, shedding and per-city
  capacity planning pay for themselves.

Do not build all of this when:

* you need it as it stands on the open internet: the API here has no
  sign-in (see [API](#api)), and every table lives in the memory of one
  process;
* you deliver next-day from a warehouse: batch route planning (a vehicle
  routing problem solved overnight) beats real-time dispatch;
* one restaurant runs its own riders: a queue and a shared map are enough,
  with no marketplace pricing or matching;
* volume is a few hundred orders a day: a single database with
  transactions and a polling job covers every failure here without sagas,
  partitions or outboxes. The patterns become worth their cost once more
  than one service owns part of the order.

### Requirements

**Functional**

* Search restaurants near a location by cuisine or dish; only restaurants
  that are open now and whose serviceability radius covers the drop point.
* Menus with live availability (limited dishes can sell out).
* Cart pricing: item prices, packaging, food tax, delivery fee by distance
  with a surge multiplier, delivery tax, coupons (percent off with a cap,
  minimum order, total limit, per-customer limit).
* Place an order exactly once per idempotency key; pay; restaurant accepts
  or rejects; kitchen marks ready; a rider is assigned, picks up and
  delivers; the customer can cancel before acceptance.
* Compensate every failure: refund after a rejection, release coupons and
  uncooked stock, reassign a silent rider, refund if the rider is lost after
  pickup.
* Live tracking (state, rider position, ETA) by polling or long-poll.
* Notifications and cache invalidation from order events.
* Observability: per-API latency, JSON logs with a request id, business
  metrics (orders per minute, assignment latency, rider utilisation, ETA
  error).

**Non-functional (targets for this design)**

| property | target |
| --- | --- |
| place order latency | p99 under 300 ms excluding the gateway (the charge runs after the 201) |
| search and menu latency | p99 under 150 ms at the dinner peak |
| tracking freshness | under 10 s from a rider ping to the customer's screen |
| order correctness | 0 double charges, 0 coupon uses over the limit, 0 portions oversold, 0 orders stuck in a non-terminal state |
| assignment | p99 under 60 s from "worth assigning" to a rider assigned |
| ETA quality | 75% of deliveries within 5 minutes of the promise, mean bias under 2 minutes |
| availability | order path 99.95% per city; a region outage fails over in minutes with no lost paid order (RPO 0); the code models the switch, not the replication or the detection |
| peak | about 5x the daily average for two hours; 2x spikes on top without losing orders (shed optional work first) |

## Architecture

![Architecture: customer, restaurant tablet and rider apps call stateless API nodes with priority shedding and per-customer tracking limits and expose /metrics; a city router sends each request to its city partition, which holds search, menu cache, pricing, the order service and saga, inventory, coupons, the rider index, dispatch, the ETA model and the outbox; a payment gateway with idempotency keys and a breaker and an outbox relay feeding push notifications and cache invalidation sit around it; each city has a home region and a standby](docs/architecture.png)

*Images generated by [`../../tools/render_diagrams.py`](../../tools/render_diagrams.py) from [`full_systems_food_delivery.py`](../../tools/diagrams/full_systems_food_delivery.py) (SVG versions: [architecture](docs/architecture.svg), [algorithms](docs/algorithms.svg), [scaling](docs/scaling.svg)). Every number in them is read from the golden files.*

```mermaid
flowchart LR
  C[Customer app] --> API[API nodes: shedding, rate limits, request id]
  T[Restaurant tablet] --> API
  R[Rider app] --> API
  API --> RT[City router: routing table]
  RT --> P[City partition]
  subgraph P[City partition, one per city]
    S[Search: geohash cells] --> E[ETA model]
    MC[Menu cache L2 + L1]
    PR[Pricing + coupons] --- O[Order service: state machine + saga]
    O --- INV[Inventory]
    O --- OB[(Outbox)]
    D[Dispatch: batched min-cost] --> RI[Rider index by 5 km block]
    D --- O
    O --> E
  end
  O -->|charge / refund, same key| G[Payment gateway]
  OB --> RL[Outbox relay] --> N[Push notifications]
  RL --> CI[Menu cache invalidator] --> MC
  API --> MC
```

### High-level design

| service | file | state | scales by |
| --- | --- | --- | --- |
| API tier | [service.go](service.go), [shedding.go](shedding.go) | none (shedder and token buckets are per node) | more nodes behind a load balancer |
| City router | [platform.go](platform.go) | routing table: city code to region | replicated config; one row per city |
| Search | [catalogue.go](catalogue.go), [geo.go](geo.go) | restaurants by precision-6 geohash cell | read replicas per city |
| Menu cache | [cache.go](cache.go) | L2 shards (TTL, stale-while-revalidate, coalescing), L1 near-cache per node for hot keys | more L2 shards; L1 absorbs hot keys |
| Pricing and coupons | [pricing.go](pricing.go), [coupons.go](coupons.go) | coupon counters and redemption rows | partition by city (coupons are city-scoped here) |
| Order service and saga | [engine.go](engine.go), [order.go](order.go) | orders, idempotency keys, history | one partition per city; split big cities by zone |
| Inventory | [inventory.go](inventory.go) | limited portions and holds by order | lives with the order (same transaction) |
| Payment client | [payment.go](payment.go) | charge ids by key, breaker state | stateless; the gateway is external |
| Outbox and relay | [outbox.go](outbox.go) | events written with the order; consumer inbox | relay per partition |
| Rider index | [riders.go](riders.go) | latest position per rider, sharded by 5 km block; hot cells can be moved | more shards; move hot cells |
| Dispatch and ETA | [dispatch.go](dispatch.go), [eta.go](eta.go) | learned prep per restaurant, bias | one dispatcher per city zone |
| Observability | [obs.go](obs.go), [metrics.go](metrics.go) | counters, gauges, histograms | scraped per node |

### API design (summary)

| method and path | purpose | notes |
| --- | --- | --- |
| `GET /v1/restaurants/search?city&lat&lng&q&limit` | restaurants near a point | open now, radius covers the drop, words match cuisine or dish |
| `GET /v1/restaurants/{id}/menu` | menu with availability | `X-Cache: hit, miss, stale, coalesced, near_hit` |
| `POST /v1/quote` | price a cart | same body as an order; coupon errors are reported, not fatal; opening hours and delivery radius are checked only by the order |
| `POST /v1/orders` | place an order | `Idempotency-Key` required; 201, or 200 with `Idempotent-Replay: true`; 422 if the key was used for another body |
| `GET /v1/orders/{id}` | order with history | |
| `GET /v1/orders/{id}/track?customer_id&after_version&wait_ms` | tracking, long-poll | only for the customer of the order; 1 poll/s per customer, burst 5; 429 with `Retry-After` |
| `POST /v1/orders/{id}/cancel` | customer cancel | only before acceptance |
| `GET /v1/restaurants/{id}/orders` | tablet inbox | |
| `POST /v1/restaurants/{id}/orders/{oid}/accept, reject, ready` | tablet actions | accept only within 3 minutes of payment |
| `POST /v1/riders/{id}/location` | rider ping `{lat,lng,seq}` | older `seq` dropped (accepted again once the last ping is 60 s old: the app restarted) |
| `GET /v1/riders/{id}/assignments` | rider's current jobs | |
| `POST /v1/riders/{id}/orders/{oid}/pickup, deliver` | rider actions | |
| `GET /v1/recommendations` | optional feature | shed first |
| `GET /v1/partitions`, `/health`, `/metrics` | operations | |

### Data model

The lesson keeps every table in memory inside a city partition; the keys
and indexes are the ones a relational or key-value store would use.

| table | key | other columns | used by |
| --- | --- | --- | --- |
| `restaurants` | `restaurant_id` (prefix = city) | name, location, geohash6, cuisines, open hours, radius km, declared prep | search, pricing |
| `restaurant_cells` | `(geohash6, restaurant_id)` | | search: scan the cells within reach |
| `menu_items` | `(restaurant_id, item_id)` | name, price, veg, limited | menu, pricing |
| `limited_stock` | `(restaurant_id, item_id)` | portions left | inventory reserve (conditional update) |
| `stock_holds` | `order_id` | lines held | release on cancel, idempotent reserve |
| `coupons` | `code` | percent, cap, minimum, total limit, used | pricing, redeem (conditional update) |
| `coupon_redemptions` | `order_id`; unique `(code, customer_id)` when per-customer | active flag | per-customer limit, release |
| `orders` | `order_id` (prefix = city) | customer, restaurant, lines, drop, quote, state, payment, charge id, attempts, rider, version, times | everything |
| `order_idempotency` | `(customer_id, idempotency_key)` | order_id, hash of the request | replay of POST /v1/orders |
| `order_history` | `(order_id, version)` | from, to, reason, at | tracking, audit |
| `outbox` | `seq` | order_id, type, data, published | relay; written in the order's transaction |
| `consumer_inbox` | `(consumer, event_id)` | | dedupe redelivered events |
| `rider_positions` | `rider_id`; index by geohash cell | lat, lng, seq, at | dispatch, tracking (not replicated cross-region) |
| `prep_estimates` | `restaurant_id` | EWMA of actual prep minutes | ETA, dispatch timing |
| `payments` (at the gateway) | `idempotency_key` (`order:charge`, `order:refund`) | charge id, amount, state | exactly one charge and one refund per order |

## How it works

![Algorithms: the order state machine with cancel and refund compensations; the timeline of five demo orders through the saga; the dispatch cost matrix with greedy against minimum-cost assignment; check-then-act races against atomic updates; learning a kitchen's real preparation time](docs/algorithms.png)

*Every number in this image is read from the golden files in [tests/regression/golden](tests/regression/golden/).*

### Deep dive 1: the order saga, its compensations and the outbox

The order is a state machine ([order.go](order.go)):
`placed -> accepted -> preparing -> ready -> picked_up -> delivered`, with
`cancelled` reachable from every state before delivery and `refunded`
after a cancel that moved money. `cancelled` is terminal only when no
money moved. Any transition outside the table is an error, which is what
stops a tablet that comes back late from cooking a cancelled order.

The saga ([engine.go](engine.go)) is orchestrated by the order service,
not choreographed, because the steps have a strict order and one owner
makes the compensations easy to read:

1. **Place.** One write creates the order, the idempotency row
   `(customer_id, key)`, the stock hold, the coupon redemption and the
   `order.placed` outbox event. A repeated POST with the same key returns
   the same order (`Idempotent-Replay: true`); the same key with another
   cart is refused (422), because answering with the first order would lose
   the second one without a word. Sold out or coupon exhausted fails here,
   before any money moves. Surge is computed again at this point, so the
   price can have gone up since the quote; an order that carries the total
   the customer saw (`expected_total_paise`) is then refused with
   `price_changed` instead of charged more.
2. **Pay.** The charge uses the idempotency key `<order>:charge`. A
   timeout is not a failure: the outcome is unknown, so the client retries
   with the same key (at most 6 attempts, with waits of 1, 2, 4, 8 and
   16 s, each +-50%), and the gateway returns the first charge. A circuit
   breaker (5 failures, 30 s open, one half-open probe) stops the retries
   from hammering a sick gateway. A call that the breaker refuses is not an
   attempt, so there is also a deadline: 10 minutes after placement an order
   that is still unpaid is cancelled (`payment_unavailable`). A decline
   cancels the order and releases stock and coupon. The gateway in this
   lesson answers at once and only reports how long a call would have taken;
   the charges run one after another inside the tick that also runs the
   timers and dispatch. A client of a real gateway needs a deadline on every
   request and a bounded pool of workers, or one slow call holds up the
   whole city.
3. **Restaurant.** The tablet must accept within 3 minutes of payment.
   Silence auto-rejects (`restaurant_timeout`) and refunds. So does a reject;
   once the restaurant has accepted, it can no longer reject (409
   `invalid_state`).
4. **Rider.** Dispatch assigns just in time (deep dive 2). A rider silent
   for 90 s before pickup loses the order, which goes back into the pool;
   silent for 10 minutes after pickup means the food is lost: refund
   (`rider_lost`). No rider 45 minutes after acceptance (`no_rider`) or no
   delivery 2 hours after acceptance (`overdue`) is refunded too.
5. **Compensate.** Release the coupon at once, and the portions if the
   kitchen had not started: food that was cooked or carried away cannot be
   sold a second time. Refund by key `<order>:refund`, retried about every
   4 s until the gateway answers, so a repeated refund is a no-op. A cancel
   that arrives while a charge is in flight does not assume "nothing was
   charged": it refunds by key (`TestRegression_CancelDuringInFlightChargeLeftMoneyTaken`).
   The refund of a charge that never landed is answered "no charge", and
   that is safe only because the same answer closes the charge key: a
   charge that arrives later is refused
   (`TestRegression_ChargeLandedAfterTheRefund`). With a gateway that does
   not promise this, a reconciliation job has to look again later.

Every state change appends an event to the outbox in the same write. The
relay publishes pending events and marks them published; if it crashes in
between, it publishes them again, so consumers keep an inbox of event ids
and drop duplicates. Two consumers here: push notifications and the menu
cache invalidator (a dish that sells out, or comes back after a cancel,
removes the cached menu as soon as the relay runs,
`TestRegression_CachedMenuKeptOfferingSoldOutDish`; a load that was already
running then is not stored,
`TestRegression_OldLoadUndidTheSoldOutInvalidation`).

### Deep dive 2: batched dispatch, stacking and the rider index

Riders ping every 5 s. The index ([riders.go](riders.go)) keeps the latest
position per rider and drops a ping whose sequence number is older than
the one it has (`TestRegression_LatePingMovesRiderBack`), unless that one is
60 s old: then the app has restarted its count. Shards are keyed
by the 5 km block (geohash precision 5) so a "riders near this restaurant"
query reads few shards. `Rebalance` can move cells that get too hot to the
least loaded shard; the partition simulation calls it, the server does not
(production would run it from a load monitor).

Dispatch ([dispatch.go](dispatch.go)) does not grab the nearest rider the
moment an order is paid. Every 30 s it takes the orders that will be ready
within 12 minutes and the free riders within 6 km who pinged in the last
90 s, and builds a cost matrix in minutes (at most 150 orders in one matrix;
more are solved in batches, the longest waiting first):

```
cost = travel to restaurant
     + 1 x minutes the rider would idle at the counter beyond 0
     + 2 x minutes the food would wait for the rider
```

(a rider idling more than 4 minutes makes the pair forbidden). The
Hungarian algorithm finds the assignment with the smallest total cost; it
is checked against brute force in `TestMinCostAssignmentMatchesBruteForce`.
Before matching, **stacking** merges two orders into one job when the
pickups are within 0.5 km, the drops within 2 km, they are ready within 5
minutes of each other, and neither drop is delayed by more than 8 minutes.

Why not greedy? In the worked example the nearest rider for the first job
(R1) is also the only good rider for the second; greedy gives R1 to the first
job, and the second job is left with a rider whose travel alone is 10 minutes
while its food waits. Total cost: greedy 37.76, batched 20.96 (R2 takes the
first job for only 0.24 more). In the dinner rush simulation the same idea
(plus learned prep times, which greedy does not have there) cuts the average
rider wait at restaurants from 9.78 to 3.93 minutes and raises "delivered
within 5 minutes of the promise" from 45.2% to 78.3%.

### Deep dive 3: consistency where it matters (coupons, last portions, payments)

Three races, each shown as the bug and the fix (`consistency_races.json`,
[consistency_test.go](consistency_test.go)):

* **Coupon limit.** The naive store reads `used`, checks `used < limit`,
  then writes `used + 1`. Five checkouts racing for a limit of 3 all pass
  the check: 5 redemptions, and the counter says 1. The fix is one
  conditional update (`UPDATE coupons SET used = used + 1 WHERE code = ?
  AND used < limit`, here a mutex-guarded compare and increment) plus a
  redemption row per order with a unique `(code, customer)` for
  per-customer coupons. 500 goroutines on a limit of 100 give exactly 100.
* **Last portion.** Same shape: two buyers both see 1 left and both get
  it. The fix reserves every limited line of a cart in one step, all or
  nothing (a cart asking for 2 when 1 is left takes nothing), keyed by
  order id so a retried reserve is not counted twice.
* **Payment retry.** A new idempotency key per attempt turns a timeout
  after a successful charge into two charges. The key `<order>:charge`
  makes the gateway return the first charge.

Everything else is allowed to be eventually consistent: a menu can be up to
90 s old (60 s fresh plus 30 s stale; the sold-out invalidation closes the
one gap that matters, except for up to 2 s in the L1 of other nodes),
search reads the catalogue directly here and would be as old as its replica
in production, tracking positions are as old as the last ping, and the
ETA model learns from deliveries minutes after they happen.

### Deep dive 4: ETAs that learn, and the dinner rush

The promise is `accept + prep + travel + handoff + bias`
([eta.go](eta.go)). Restaurants declare a prep time, but busy kitchens are
slower, so the model keeps an EWMA (alpha 0.3) of the real prep time per
restaurant. In the worked example Wok Express declares 18 minutes and
really takes 24 to 27: the estimate moves 18 -> 20.4 -> ... -> 24.9 in
eight orders, and the share of deliveries within 5 minutes of the promise
goes from 0% to 100%.

A global bias term corrects the rest. The first version integrated the
error of the corrected promise; because the outcome arrives about 35
minutes after the promise, it kept correcting after the error was gone and
swung between early and late. The fix estimates the raw model's error
directly (EWMA of `actual - raw`, rate 0.02), which settles without
overshoot: 1.66, 2.4, 2.73, 2.88, 2.95 minutes after every 40 deliveries
(`TestRegression_ETABiasIntegratorOscillates`).

The dinner rush itself is handled by three mechanisms, all in the
simulations below: the two-level menu cache (L2 with stale-while-revalidate
and request coalescing, L1 on each API node for keys read at least 20
times a second), priority load shedding (critical work: placing and
cancelling orders, tablet and rider actions; normal: search, menu, quote,
tracking; optional: recommendations), and per-customer tracking limits with
long-poll so a customer's app does not poll every second. A poll that waits
does no work, so it gives its slot under the concurrency limit back and
counts against its own limit (10,000 waiting polls a node; one more is
answered at once): otherwise 218 waiting customers would shut out every menu
read on an idle node (`TestWaitingLongPollsLeaveRoomForMenus`).

### Other parts

* **Search** ([catalogue.go](catalogue.go)): the drop point's precision-6
  geohash cell (about 1.2 km x 0.6 km) and all cells within the largest
  search radius (8 km here: 405 cells; the restaurants of the seeded cities
  deliver 4 to 7 km) are scanned; candidates are
  filtered by their own radius, open hours (which can wrap past midnight)
  and words in cuisines or dish names, then ranked by 2 x rating minus
  distance in km.
* **Pricing** ([pricing.go](pricing.go)): packaging Rs 5 per item, food
  tax 5% of items plus packaging, delivery fee Rs 25 up to 3 km plus Rs 8
  per started km after that, times surge, delivery tax 18% of the fee.
  Surge is `1 + 0.25 x (orders waiting / free riders nearby - 1)`, rounded
  to 0.1, capped at 2. Money is integer paise.
* **Tracking** ([service.go](service.go)): `after_version` and `wait_ms`
  make the request a long-poll that returns at the next change; the
  response says when to poll next (5 s, or 15 s while the node is
  degraded).

## Worked examples

All examples run on a virtual clock that starts at 19:00 IST in
Koramangala, Bengaluru (12.9352, 77.6245), with six demo restaurants. Run
them with `go run ./cmd/demo` (each prints its checks) or regenerate the
golden files with `make golden`.

### 1. Search, menus and the cache (`search_and_menu.json`)

Searching "biryani" scans 405 cells and finds 6 candidates: one is out of
its own 5 km radius (Hill View Biryani House, 6.5 km away), one is closed
(Morning Bakes), two do not match. Two come back:

| restaurant | distance | ETA | matched dishes |
| --- | --- | --- | --- |
| Spice Route Biryani | 0.58 km | 19.3 min | Chicken Dum Biryani, Paneer Biryani |
| Wok Express | 2.5 km | 29.8 min | Chicken Biryani Bowl |

At 00:30 only Late Night Rolls (open 18:00 to 02:00) is listed. The menu
cache serves miss, hit, stale (after the TTL, while one background load
refreshes it), hit, then a miss right after the key is invalidated (the
example does it by hand; in the server the outbox consumer does it when a
dish sells out). 50 readers arriving together on a cold
menu cause 1 database load (49 coalesced). One node reading one menu 60
times in 2.4 s answers 40 from its L1 near-cache and sends 20 to L2.

### 2. Cart pricing (`cart_pricing.json`)

2 x Chicken Dum Biryani (Rs 329) and 1 x Raita (Rs 49), in paise:

| cart | subtotal | packaging | food tax | distance | surge | delivery fee | delivery tax | discount | total |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| near, no surge | 70700 | 1500 | 3610 | 0.58 km | 1.0 | 2500 | 450 | 0 | 78760 |
| far, surge | 70700 | 1500 | 3610 | 4.62 km | 1.2 | 4920 | 886 | 0 | 81616 |
| near, WELCOME50 | 70700 | 1500 | 3610 | 0.58 km | 1.0 | 2500 | 450 | 10000 | 68760 |

WELCOME50 is 50% off capped at Rs 100. On a Rs 49 raita alone it does not
apply ("order total is below the coupon minimum") and the quote still
comes back with the error, at 8620 paise. Surge for 10 free riders: 1.0
at 8 orders waiting, 1.1 at 12, 1.3 at 20, 1.5 at 30, 2.0 (the cap) at 60.

### 3. Five orders through the saga (`order_saga.json`)

```
t+0m00s A placed: total 65190 paise, payment pending, promised in 20.78 min
t+0m00s E cancelled by the customer before any charge: payment none
t+0m10s A after the first payment round: state placed, payment captured, attempts 1
t+0m10s B after the first payment round: state placed, payment captured, attempts 1
t+0m10s C after the first payment round: state cancelled, payment failed, attempts 1
t+0m10s D after the first payment round: state placed, payment pending, attempts 1
t+0m20s D retried with the same key: payment captured, attempts 2, charges at the gateway 1
t+0m20s B rejected by the restaurant after payment
t+0m30s B refund settled: state refunded, payment refunded
t+0m30s A and D accepted: expected ready at t+15m30s
t+3m40s A dispatched to blr-d2, 11 min before the food is ready (D batched with A: true)
t+15m30s A and D ready
t+15m40s rider blr-d2 picked up 2 order(s)
t+18m00s A and D delivered: A took 18.0 min (promised 20.8)
```

(order ids shortened to A to E; the full lines are in the golden file). The
tablet said 12 minutes; the platform planned with its own estimate for that
kitchen, 15 minutes (the declared time, since nothing was learned yet). A
duplicate POST of A returns A again (5 orders in the system, not 6). The
thali starts with 3 portions, A and C take all of them, C's decline gives 2
back. At the gateway: 3 charges, Rs 1,598.00 captured, Rs 565.90 refunded, 0
orders charged twice, and captured minus refunded equals the delivered
orders.

### 4. Races: the bug and the fix (`consistency_races.json`)

| race | check, then write | atomic step |
| --- | --- | --- |
| coupon limit 3, 5 concurrent checkouts | 5 redemptions (counter says 1) | 3 (`ok, ok, ok, limit reached, limit reached`) |
| last portion, 2 buyers | sold 2 | first ok, second sold out; the first buyer's retry is ok, not counted twice |
| payment timeout, then retry | 2 charges (new key each time) | 1 charge (`ch_00003`, same key) |
| 500 goroutines, coupon limit 100 | | 100 succeed, counter 100, 100 redemption rows |

### 5. Dispatch: greedy against batched (`dispatch_batching.json`)

Three jobs, three riders; each cell is cost (travel, idle, food waiting):

| | J1 | J2 | J3 |
| --- | --- | --- | --- |
| R1 | 4.00 | 7.72 | 15.19 |
| R2 | 4.24 | 27.01 | 9.00 |
| R3 | 9.58 | 24.76 | 9.00 |

Greedy (each job takes its nearest free rider in turn): J1 -> R1, J2 ->
R3, J3 -> R2, total 37.76. Minimum cost: J1 -> R2, J2 -> R1, J3 -> R3,
total 20.96. In another pool, o10 and o11 (same restaurant area, drops
close, ready together at t+7m00s) are stacked into one job and o12 rides
alone.

### 6. ETA and tracking (`eta_and_tracking.json`)

| | promise | bias | mean abs error | within 5 min | later than promised |
| --- | --- | --- | --- | --- | --- |
| declared prep (18 min) | 31.27 min | 7.38 min | 7.38 min | 0% | 100% |
| learned prep (24.94 min) | 38.21 min | 0.43 min | 0.9 min | 100% | 75% |

The learned promise is longer and right; a short promise that is always
broken is worse for the customer and for support. A long-poll on the
order wakes on the change (version 1 to 2). The tracking limit (0.2 per
second, burst 2 in this example) allows polls 1 and 2, refuses 3 and 4
with "retry after 5 s", and allows poll 5 five seconds later.

### 7. Failure drills (`failure_drills.json`)

| drill | what happens |
| --- | --- |
| gateway slow (5 s for a minute; client timeout 2 s; 8 orders) | after 10 s the breaker is open, 5 gateway calls, 3 skipped; after recovery all 8 captured, breaker opened twice, 14 calls, 0 charged twice |
| tablet offline | paid at t+0m10s; still placed at t+3m00s; cancelled at t+3m20s (`restaurant_timeout`), refunded at t+3m30s; a late accept gets "too late" |
| rider offline before pickup | assigned at t+0m40s, silent, back in the pool at t+2m20s, reassigned to blr-d1 at t+4m40s (food ready t+10m10s) |
| rider offline after pickup | picked up at t+10m10s, silent; refunded at t+20m20s, reason `rider_lost` |
| region outage (south, home of Bengaluru) | Bengaluru requests fail while down, Mumbai is unaffected; failover moves blr to west; the paid order is there (the drill models the switch: both regions are one process, so this does not prove replication); rider positions come back with the next ping |
| outbox relay crash | 4 events published, crash before marking; the next run publishes the same 4; the inbox drops 4 duplicates; 4 notifications sent |

## Real-world examples

These are public, general descriptions; details of any company's system
are not public and change often.

* **Zomato and Swiggy** (India) run marketplaces with this shape:
  restaurant discovery by location, a delivery fee that varies with
  distance and demand, coupons, and live tracking of a delivery partner.
  Both have written publicly about dinner peaks, rider assignment and
  delivery time prediction as core engineering problems.
* **DoorDash** has described in its engineering blog dispatch as an
  optimisation problem over a batch of orders and drivers rather than
  first-come matching, and the use of machine-learned estimates of
  preparation and travel time.
* **Uber Eats** shares infrastructure ideas with ride hailing; Uber
  open-sourced the H3 hexagonal grid, a common alternative to geohash
  cells for location indexes.
* **Payment idempotency keys** as used here follow the publicly
  documented pattern of payment APIs such as Stripe's `Idempotency-Key`
  header.

## Trade-offs

| choice | gain | cost |
| --- | --- | --- |
| orchestrated saga (one order service) | one place to read the workflow and its compensations | the order service is on every path; must be partitioned and highly available |
| charge right after placement | no stock or rider held for unpaid orders | a reject after payment needs a refund (minutes for the customer's bank) |
| outbox instead of publishing directly | no lost or phantom events | events arrive a little later; consumers must dedupe |
| batched dispatch every 30 s | 44% lower total cost in the example; riders wait less | up to 30 s added before assignment (12.2 s p50 in the rush) |
| just-in-time assignment (12 min horizon) | riders are not parked at restaurants | the customer learns later who comes (p50 420 s after acceptance, greedy 260 s); late assignment if the fleet is short (p99 510.6 s with 1,100 riders) |
| learned prep times | promises that hold (78.3% within 5 min) | longer promises at first; needs per-restaurant history |
| geohash cells | simple prefixes, works with any key-value store | uneven cell sizes near the poles (irrelevant for one country); hexagons have uniform neighbours |
| shard rider index by 5 km block | 5 shards per nearby query instead of 16 | hot blocks: busiest shard 3.79x the mean; moving hot cells evens that out (1.42x) but a query then reads 10.6 shards |
| city partitions with a routing table | a launch moves no existing city | a table to operate; one very big city needs a second level |
| stale-while-revalidate on menus | p99 1.87 ms, 6 loads of the viral menu | a menu up to TTL + 30 s old (sold-out invalidation covers the case that matters) |

## Back-of-the-envelope

Assumptions for a large national platform (round numbers, not any
company's real figures): 3 million orders a day, 40% of them in the two
dinner hours, 30 minutes average delivery, 250,000 riders online at the
peak, 20 browse requests (search, menus) per session and 5 browsing
sessions per order placed.

* **Orders at peak:** 3,000,000 x 0.4 / 7,200 s = **about 170 orders/s**
  nationally. The busiest city at 20% of that: 34 orders/s, about 2,000 a
  minute. (The lesson's simulated city peaks at 74 a minute, a mid-sized
  city or one zone of a big one.)
* **Browse reads:** 170 x 20 x 5 = **17,000 search and menu requests/s**.
  Cached menus make this cheap; the database sees cache misses only.
* **Tracking:** in-flight orders at peak = 170/s x 1,800 s = 306,000. One
  poll every 5 s = **61,000 requests/s**; long-poll with 25 s waits cuts
  the request rate to about 12,000/s at the cost of open connections: about
  4,400 waiting polls on each of 69 nodes, under the limit of 10,000.
* **Rider pings:** 250,000 / 5 s = **50,000 writes/s**, 100 bytes each:
  5 MB/s. Only the latest position is hot (250,000 x 100 B = 25 MB);
  history goes to cheap storage for disputes and ETA training.
* **Payments:** about 170 charges/s at peak plus retries and refunds;
  small for the gateway, but every one must be idempotent.
* **Storage:** an order with its history and outbox events is about 6 KB:
  3,000,000 x 6 KB = **18 GB a day**, about 6.5 TB a year before
  compression. Orders are cold after a few days; keep 90 days hot.
* **Dispatch:** a city zone with 300 waiting orders and 400 free riders
  is two matrices of 150 x 400 every 30 s (150 orders is the cap). The
  Hungarian algorithm is O(n^2 m) for n orders and m riders: at most
  150 x 150 x 400 = 9 million steps each, a few milliseconds. Bigger zones
  are split.

## Failure modes

* **Payment gateway slow or down.** Timeouts are not failures; retries use
  the same key with backoff, the breaker stops calls while it is clearly
  down, and orders wait in `payment pending`. After 6 attempts, or 10 minutes
  after placement, the order is cancelled and refunded by key in case a
  charge landed (`TestRegression_GatewayDownForHoursChargedOldOrders`).
* **Restaurant tablet offline.** Auto-reject 3 minutes after payment and
  refund; a late accept is refused. Repeated timeouts should take the
  restaurant offline in search (not built here).
* **Rider app offline.** Before pickup: reassign after 90 s of silence.
  After pickup: after 10 minutes, refund the customer (a support case would
  be opened too; not built here). Positions ignore late pings.
* **Region outage.** The routing table moves the city to its standby
  region. In the design, orders and payments were replicated synchronously
  and rider positions were not. No rider could ping and no tablet could
  accept during the outage, so riders get the full silence threshold again
  before anything is reassigned (`TestRegression_FailoverWroteOffEveryBusyRider`)
  and restaurants the full 3 minutes
  (`TestRegression_OutageRejectedEveryPaidOrder`). The code models the
  switch and these timers. It does not replicate anything (both regions are
  one process) and does not detect an outage: `SetRegion` and `Failover` are
  called by the drill and the tests, no route does it.
* **Outbox relay crash.** At-least-once delivery; consumers dedupe by
  event id.
* **Thundering herd on a viral menu.** Coalescing, stale-while-revalidate
  and the L1 near-cache keep the database at 6 loads for that menu.
* **Overload.** Shed optional work, then normal, keep critical; the
  degraded flag (10 s) also slows tracking polls to 15 s.
* **Slow or broken clients.** A body has 10 s and 64 KB, headers 5 s and
  16 KB. The body is read before the request takes a slot, so a few hundred
  unfinished requests cannot block the orders of a node
  (`TestUnfinishedBodiesDoNotBlockOrders`). A coordinate off the map is a
  400 (`TestRegression_SearchAtThePoleAteAllMemory`), and a handler that
  panics answers 500 and gives its slot back.
* **Hot rider cells.** Move cells to the least-loaded shard (`Rebalance`,
  not called by the server); drop late pings by sequence number.

## Going deeper: running it at scale

![Food delivery at scale: the dinner rush timeline and four dispatch setups compared on assignment p99, rider wait, ETA within 5 minutes and rider utilisation; menu p99 and database loads for three cache setups; overload with and without priority shedding per class; rider ping partitions by busiest shard and shards per query; launching a city with hash mod N against a routing table](docs/scaling.png)

*Every number in this image is read from the golden files written by the simulations ([internal/sim](internal/sim/)).*

### 1. Scaling and partitioning

* **By city first.** Orders, restaurants and riders never cross a city,
  so a city is the natural partition: its order service, inventory,
  coupons, rider index and dispatcher live together, and every id carries
  the city prefix (`blr-o000001`), so the router finds the partition
  without a lookup service.
* **A routing table, not `hash(city) mod N`.** With 40 cities on 8 hash
  partitions, adding one partition moves 39 cities (97.5%); the routing
  table moves 0 and the new city (Pune here) starts as its own partition
  with nothing else touched (`TestRegression_HashModNMovedCitiesOnLaunch`,
  `TestLaunchCityLeavesOthersAlone`).
* **Then by cell inside a city.** Rider pings are the biggest write load.
  With 20,000 riders (35% in three hotspots) pinging every 5 s:

| layout | busiest shard / mean | busiest shard updates/s | shards read per nearby query |
| --- | --- | --- | --- |
| 1 shard | 1.00 | 4,000 | 1 |
| 16 shards, hash(cell) | 1.50 | 373.9 | 16 |
| 16 shards, hash(5 km block) | 3.79 | 947.2 | 5 |
| 16 shards, block + 24 hot cells moved | 1.42 | 355.5 | 10.6 |

  Hash by cell spreads load but every query reads every shard; blocks keep
  queries local but hotspots overload one shard; moving the hot cells evens
  the load, and a query then reads about two thirds of the shards. 2,161 late
  pings were dropped by sequence number.
* **Big cities** split the order and dispatch partition by zone (a ring of
  5 km blocks); a rider near a zone border is visible to both dispatchers,
  and the assignment is a conditional write on the rider row.
* **Stateless API nodes** scale horizontally; the menu cache's L1 is per
  node, L2 is sharded by restaurant id.

### 2. Consistency choices

| data | consistency | why |
| --- | --- | --- |
| order state, payment state | strong, single writer per city partition, synchronous standby (design, not built) | money and the customer's promise |
| coupon usage, limited stock | strong, conditional update in the order's transaction | the races in worked example 4 |
| payments at the gateway | exactly once per idempotency key | retries after timeouts |
| outbox to consumers | at least once, inbox dedupe | notifications and invalidation can repeat, not vanish |
| menus | eventual (TTL 60 s, stale 30 s), invalidated by event when a dish sells out or comes back | read-heavy, a few seconds old is fine |
| search | read directly from the catalogue here; eventual with read replicas | the same |
| rider positions | latest wins by sequence number, not replicated cross-region | 5 s old anyway; rebuilt from the next ping |
| ETA model | eventual, learned after delivery | statistical |

### 3. Failure handling

| failure | how detected | mitigation | test that proves it |
| --- | --- | --- | --- |
| payment gateway slow | `payment_calls_total{outcome="timeout_or_error"}`, `payment_breaker_open` | 2 s timeout, retry with the same key and backoff, breaker 5 fails / 30 s | `TestPaymentClientTimesOutSlowCalls`, `TestBreakerOpensProbesAndCloses`, `TestTimeoutAfterChargeRetriesWithTheSameKey`, `TestRegression_PaymentRetryWithNewKeyChargesTwice` |
| payment gateway down for hours | `payment_breaker_open`, orders in `placed` | cancel 10 minutes after placement | `TestRegression_GatewayDownForHoursChargedOldOrders` |
| gateway charged but answer lost, then customer cancels | order in `payment pending` with attempts | refund by key on cancel | `TestRegression_CancelDuringInFlightChargeLeftMoneyTaken`, `TestGivingUpOnPaymentRefundsWhateverWasCharged`, `TestRegression_ChargeLandedAfterTheRefund` |
| restaurant tablet offline | no accept 3 min after payment | auto-reject, refund, refuse late accepts | `TestAcceptTimeoutAutoRejects`, `TestRegression_LateAcceptAfterWindowCookedACancelledOrder` |
| restaurant rejects after payment | reject call | refund, release stock and coupon | `TestCompensationRejectAfterPayment` |
| rider offline mid-delivery | no ping for 90 s (before pickup) or 10 min (after) | reassign, or refund as `rider_lost` | `TestSilentRiderIsReplacedThenLostAfterPickup` |
| no rider available | no rider 45 min after acceptance | refund | `TestNoRiderTimeoutRefunds` |
| kitchen or rider never finishes | not delivered 2 h after acceptance | refund (`overdue`) | `TestOrderOverdueAfterTwoHoursIsRefunded` |
| region outage | requests return 503 `region_unavailable` (detection is not built) | fail the city over to its standby; restart the timers of riders and tablets | `TestRegionFailover`, `TestRegression_FailoverWroteOffEveryBusyRider`, `TestRegression_OutageRejectedEveryPaidOrder` |
| outbox relay crash | `outbox_backlog` not draining | redeliver; consumers dedupe | `TestOutboxRelayCrashRedeliversAndInboxDedupes` |
| late or reordered rider pings | sequence number not higher than stored | drop, unless the stored one is 60 s old (the app restarted) | `TestRegression_LatePingMovesRiderBack`, `TestRegression_RestartedRiderAppWasIgnored` |
| viral restaurant | hot-key detector (20 reads/s on a node) | L1 near-cache, coalescing, stale-while-revalidate | `TestMenuCacheTTLStaleAndCoalescing`, `TestHotKeysAndNearCache` |
| overload | in-flight requests over the class share | shed optional, then normal | `TestShedderSharesByClass`, `TestOptionalWorkIsShedBeforeOrders`, `TestWaitingLongPollsLeaveRoomForMenus` |
| clients that send slowly | `http_requests_total{code="408"}` | 10 s for a body, read before a slot is taken | `TestBodyThatNeverArrivesGets408`, `TestUnfinishedBodiesDoNotBlockOrders` |
| tracking storm | per-customer token bucket | 429 with `Retry-After`, long-poll | `TestTokenBucket`, `TestTrackingIsRateLimitedPerCustomer` |

### 4. Observability

Every request writes one JSON log line (`log/slog`) with `request_id`
(from `X-Request-Id` or generated, and echoed back), `route`, `status` and
`duration_ms`; paths without a route share the route `other`. The order
service logs every transition with `city` and `order_id`, and a cancel with
its reason. `GET /metrics` serves Prometheus text:

* `http_request_duration_seconds{route}` (histogram, p50/p95/p99 per API),
  `http_requests_total{route,code}`, `requests_shed_total{class}`,
  `requests_rate_limited_total{route}`, `http_in_flight`,
  `long_polls_waiting`;
* `orders_placed_total{city}`, `orders_per_minute{city}`,
  `orders_in_flight{city,state}`, `orders_finished_total{state}`,
  `order_transitions_total{to}`;
* `assignment_latency_seconds`, `rider_assignments_total{kind}`,
  `riders_online{city}`, `rider_utilisation{city}`;
* `eta_abs_error_seconds`, `eta_bias_minutes{city}`,
  `delivery_duration_seconds`;
* `payment_calls_total{op,outcome}`, `payment_breaker_open{city}`,
  `coupon_redemptions_total{result}`, `inventory_reservations_total{result}`,
  `menu_cache_reads_total{outcome}`, `outbox_backlog{city}`,
  `outbox_published_total{city}`.

| SLI | metric | SLO |
| --- | --- | --- |
| order placement latency | `http_request_duration_seconds{route="place_order"}` p99 | under 300 ms |
| search and menu latency | same, `search` and `menu` | p99 under 150 ms |
| orders completing | `orders_finished_total` / placed, per hour | 99.9% terminal within 2 hours, 0 stuck |
| money correctness | reconciliation: captured minus refunded = delivered value | exact, daily |
| assignment latency | `assignment_latency_seconds` p99 | under 60 s |
| ETA quality | `eta_abs_error_seconds` share under 300 s; `eta_bias_minutes` | 75% within 5 min; bias within 2 min |
| tracking freshness | time from ping to response (rider position age) | under 10 s |

Alerts: placement p99 over 300 ms for 5 minutes; `payment_breaker_open`
for more than 2 minutes; `orders_in_flight{state="placed"}` growing for
10 minutes (payments or tablets stuck); `outbox_backlog` over 1,000 for 5
minutes; `assignment_latency_seconds` p99 over 120 s (fleet short: raise
surge, pay incentives); `eta_bias_minutes` outside plus or minus 3;
`requests_shed_total{class="critical"}` above 0; any reconciliation
difference.

### 5. Load test

`make load-test` has two halves.

**Deterministic simulations (virtual clock, same numbers every run).**
One city from 19:00 to 21:30 IST on a 10 s step: orders ramp from 15 to 60
a minute by 19:20, hold, and fall back by 20:30 (4,269 orders); 400
restaurants with Zipf popularity, kitchens slow down with load, 2% of
tablets offline, 2% of orders rejected, 1% of payments declined, 3% time
out once; riders at 16 to 22 km/h, silent for 15 minutes after 0.25% of the
assignments and 0.25% of the pickups; 12% use a coupon, and 30% of the
orders at a restaurant with a limited dish add it (6% of all orders).

| dispatch | riders | assign p50 / p99 s | acceptance to assignment p50 / p99 s | deliver p50 / p95 min | rider wait at restaurant min | stacked | riders busy (19:20 to 20:00) | ETA bias min | within 5 min |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| greedy, declared prep times | 1,500 | 260 / 640 | 260 / 640 | 37.0 / 51.8 | 9.78 | 0% | 88.6% | 6.75 | 45.2% |
| batched 30 s, learned prep | 1,500 | 12.2 / 29.5 | 420 / 1,520 | 35.0 / 51.3 | 3.93 | 0% | 74.4% | 1.49 | 78.3% |
| batched + stacking | 1,500 | 12.2 / 29.5 | 420 / 1,520 | 35.3 / 51.5 | 3.87 | 7.2% | 71.9% | 1.59 | 76.3% |
| batched + stacking, 1,100 riders | 1,100 | 150.2 / 510.6 | 590 / 1,600 | 36.0 / 52.7 | 3.35 | 21.8% | 86.4% | 2.21 | 71.3% |

The two "assign" columns use different clocks. The first starts when an
order is worth assigning: at acceptance for greedy, 12 minutes before the
food is expected for batched dispatch. It says whether riders are short, not
which method is faster. The second starts at acceptance in every row, and
there batched dispatch is later than greedy, on purpose: it waits until a
rider would not have to. Compare the methods by delivery time, rider wait
and busy riders.

Every configuration: 4,269 placed, 0 stuck in a non-terminal state, 0
charged twice, 0 coupon redemptions over a limit, 0 portions oversold,
money balanced. Greedy commits riders early but does not deliver sooner:
they are sent to kitchens that are not ready (9.78 minutes waiting) and are
then busy when the next orders arrive. Stacking happens mostly when riders
are short: with 1,100 riders, 21.8% of orders share a rider (7.2% with
1,500) and the fleet still delivers at a p50 of 36 minutes.

Per-API latency at 4,000 requests/s for 60 s over 8 API nodes (database
pool 20 x 30 ms, so about 640 loads a second; one viral restaurant takes
about 11.5% of menu reads):

| configuration | menu p99 ms | database menu loads (most asked for in one second) | loads of the viral menu | hottest L2 shard |
| --- | --- | --- | --- | --- |
| no cache | 126,450 | 120,207 (2,101) | 13,802 | 21.9% |
| cache, TTL 10 s only | 35.86 | 3,019 (708) | 45 | 22.1% |
| + stale-while-revalidate, coalescing, L1 hot keys | 1.87 | 2,400 (376) | 6 | 13.9% (even 12.5%) |

With the full cache, p99 is search 18.17 ms, tracking 1.87 ms, quote 4.98
ms and place order 14.93 ms. Without a cache the database pool saturates
and menu requests queue for minutes.

Overload on one node (32 workers, limit 128 in flight; a request older
than 2 s is useless):

| configuration | offered | goodput | wasted | critical in time | normal in time | optional in time |
| --- | --- | --- | --- | --- | --- | --- |
| dinner load (0.9x), shedding on | 2,800/s | 2,791/s | 0% | 99.9% | 100% | 99.8% |
| spike 2x, no shedding | 6,200/s | 416/s | 86% | 6.7% | 6.7% | 6.8% |
| spike 2x, priority shedding | 6,200/s | 3,791/s | 0% | 99.9% | 60.5% | 0.1% |

**Real HTTP run (machine-dependent).** 32 client goroutines place 2,000
orders in 3 cities against the real service on 127.0.0.1 with real HTTP:
search, menu, quote, place (every tenth POST sent twice), tablets accept
(92%), reject (4%) or stay silent (4%), riders ping, fetch assignments,
pick up and deliver, customers track. Limited dishes have 2 portions each
and a FLASH100 coupon is limited to 40 uses per city, so sold-out and
coupon races happen for real. The service clock is a manual clock advanced
by the test, so timeouts fire without waiting. Sample run on a 4-core
machine that was busy with other work (load average about 35):

```
25610 requests in 5.35s: 4788 req/s; HTTP status counts map[200:21919 201:1981 409:1266 422:9 429:435]
  api                requests    p50 ms    p95 ms    p99 ms
  menu                   2000      2.73     27.36     37.34
  place_order            3456      1.68     25.51     37.99
  quote                  2000      2.33     24.75     37.47
  rider_action           3576      1.04     13.19     33.62
  rider_assignments      1350      1.19     10.99     26.20
  rider_location         4926      1.02     12.39     25.42
  search                 2000      8.68     41.99     61.93
  tablet_action          3669      2.12     16.61     26.68
  tablet_orders           584      3.68     18.43     32.29
  track                  2049      0.87      9.90     21.54
orders created 1981 (duplicate POSTs replayed 200, retried without the sold-out dish 79, without the coupon 1196, gave up map[retries_used_up:19]); dispatch rounds 3; tracking polls rate limited 435
final states map[cancelled_no_charge:13 delivered:1788 refunded:180]; non-terminal 0; charged twice 0; captured 73350360 - refunded 6381960 paise balances with delivered: true
coupon FLASH100 (limit 40 per city) in use map[blr:35 bom:35 del:35]; oversold portions 0; /metrics: orders_placed_total 1981, http_requests_total 25610
OK: no order stuck, no double charge, money balances, no coupon overuse, nothing oversold, client counts equal /metrics
```

The run fails (exit 1) if any order is non-terminal, any order has more
than one charge, captured minus refunded differs from the value of
delivered orders, a coupon is used more than its limit or differently
from the delivered orders that carry it, a portion is oversold, a replay
returns a different order, or the client's counts differ from `/metrics`.
Ten runs in a row (`go run ./cmd/loadtest -http-only -repeat 10`) all
passed, at 4,500 to 5,200 requests/s on that busy machine; with the machine
to itself the run reached 27,000 to 32,000. Final states vary slightly
between runs because goroutines interleave differently.

### 6. Capacity planning

Using the back-of-the-envelope peak (170 orders/s nationally, 17,000
browse requests/s, 61,000 tracking polls/s, 50,000 rider pings/s) and the
simulated node (about 3,100 requests/s per node before shedding, from the
0.9x run at 2,800/s), with nodes run at 60% so a 2x spike is absorbed by
shedding optional work:

| component | load at peak | per unit | units at 60% |
| --- | --- | --- | --- |
| API nodes (browse + tracking + pings + orders) | about 128,000 req/s | 3,100 req/s | about 69 in all, plus a region's worth of standby |
| menu cache L2 | at most 17,000 reads/s (searches are not cached), 98% hits in the simulation | 50,000 reads/s per shard | 2 to 4 shards per region (more for hot-key headroom) |
| order partition (busiest city) | 34 orders/s, about 20 writes each | 2,000 writes/s per primary | 1 primary + synchronous standby; split by zone past about 5,000 writes/s |
| rider index | 50,000 pings/s nationally, 10,000/s in the busiest city | not measured; with 16 shards the busiest gets 10,000 / 16 x 1.42 = about 890/s | 16 shards in the busiest city with hot cells moved |
| dispatch | two 150 x 400 matrices per zone every 30 s | a few ms | one dispatcher per zone; a few cores per city |
| outbox relay | about 7 events per order: 1,200/s | 5,000/s per relay | 1 per partition |

Rider capacity is the other plan: the simulation shows 1,500 riders for a
peak of 74 orders a minute keeps assignment p99 under 30 s; 1,100 riders
still delivers every order but assignment p99 rises to 510.6 s. Plan
riders per zone so that utilisation in the peak hour stays under about
75%, and use surge pricing and rider incentives for the rest.

### What changes at 10x and 100x

* **10x (30 million orders a day).** More cities, and the big cities split
  into zones, each its own order and dispatch partition with a routing
  table entry. Search moves from scanning cells in memory to a search
  index per city (dish names, synonyms, typo tolerance, see
  [search autocomplete](../../search-autocomplete/)). Tracking moves to
  server push (WebSocket or server-sent events) through a fan-out tier, as
  polls dominate request volume. Rider pings go through a log (for
  example Kafka) partitioned by cell, with the index as a consumer. ETA
  and prep models become trained models with features (weather, time of
  day, restaurant load) and are calibrated per zone. Payment and refund
  reconciliation runs continuously, not daily.
* **100x (300 million orders a day, a planet-scale marketplace).** Cities
  become independent cells that can run in any region, with a global
  directory only for accounts and payment methods. Dispatch becomes a
  continuous optimisation with predicted demand (pre-positioning riders
  before the rush) and multi-pickup routes, not 30 s batches. Coupons and
  limits become a budget service with pre-allocated quotas per city, so
  no global counter is hot. Data for ETA training and fraud detection
  needs its own pipeline and storage (petabytes of positions a year), and
  regional failover is rehearsed on a schedule rather than trusted.

## API

| method and path | request | response |
| --- | --- | --- |
| `GET /v1/restaurants/search` | `city` (name or code), `lat`, `lng`, `q`, `limit` | `{degraded, results:[{id, name, cuisines, distance_km, rating, eta_minutes, matched_dishes}], stats}` |
| `GET /v1/restaurants/{id}/menu` | | `{restaurant_id, name, open, cuisines, items:[{id, name, price_paise, veg, available, left}]}`, header `X-Cache` |
| `POST /v1/quote` | `{customer_id, restaurant_id, items:[{item_id, qty}], drop:{lat, lng}, coupon}` | quote with every line, tax, fee, surge, discount and `total_paise`; `coupon_error` if the coupon is unknown, used up, already used by this customer or below its minimum |
| `POST /v1/orders` | same body, optionally `expected_total_paise` (the total the customer saw), header `Idempotency-Key` (at most 128 characters) | 201 order; 200 and `Idempotent-Replay: true` on a repeat |
| `GET /v1/orders/{id}` | | order: state, payment, charge id, quote, ETA, history, version |
| `GET /v1/orders/{id}/track` | `customer_id` or `X-Customer-Id` (required, the customer of the order), `after_version`, `wait_ms` | `{tracking:{order_id, state, version, eta_minutes, promised_by, rider}, poll_after_ms}` |
| `POST /v1/orders/{id}/cancel` | `{customer_id}` | order |
| `GET /v1/restaurants/{id}/orders` | | `{orders:[...]}` |
| `POST /v1/restaurants/{id}/orders/{oid}/accept` | `{prep_minutes}` | order; the server plans with the platform's own estimate and ignores the number (it counts only when learning is switched off) |
| `POST /v1/restaurants/{id}/orders/{oid}/reject` | `{reason}` | order (cancelled, refund pending) |
| `POST /v1/restaurants/{id}/orders/{oid}/ready` | | order |
| `POST /v1/riders/{id}/location` | `{lat, lng, seq}` | `{accepted, cell}` (`accepted` is false for a late ping); `seq` should keep growing over restarts of the app, for example the send time in ms |
| `GET /v1/riders/{id}/assignments` | | the rider's orders |
| `POST /v1/riders/{id}/orders/{oid}/pickup`, `/deliver` | | order |
| `GET /v1/recommendations` | | optional feature (shed first) |
| `GET /v1/partitions` | | cities with home, standby and active region |
| `GET /health`, `GET /metrics` | | |

Errors are `{"error": message, "code": code}`: 400 `bad_request`, 403
`wrong_actor`, 404 `not_found`, 405 `method_not_allowed`, 408
`body_timeout` (10 s), 409 `sold_out`, `coupon_exhausted`,
`coupon_already_used`, `price_changed`, `payment_pending`,
`accept_timed_out`, `invalid_state`, 413 `body_too_large` (64 KB), 422
`invalid_cart`, `coupon_invalid`, `closed`, `not_serviceable`,
`wrong_city`, `idempotency_key_reused`, 429 `rate_limited` (with
`Retry-After` and `retry_after_ms`), 500 `internal`, 503
`region_unavailable`, or 503 `shed` with `X-Shed-Reason: <class>` and
`Retry-After: 2`.

**There is no sign-in.** The customer, restaurant and rider ids in the path
and the body are believed, and order ids are easy to guess (`blr-o000001`,
`blr-o000002`), so anybody who can reach the server can read an order, take
the customer id from it and cancel it, or press a restaurant's buttons. The
`wrong_actor` check catches mistakes, not attackers. A real system checks a
token at the gateway and takes these ids from it, never from the request.

## How to run

Go 1.22 or newer; the folder is its own module (standard library only).

```
make test        # unit, integration (real HTTP on port 0) and regression tests
make run         # the API on 127.0.0.1:18142, clock starting at 19:30 IST
make run-all     # every worked example with its checks, then a smoke test of the server on port 18142
make load-test   # simulation tables plus one real HTTP run (about 20 s)
make golden      # rewrite tests/regression/golden (only for an intended change)
go run ./cmd/loadtest -http-only -repeat 10   # the real HTTP run ten times
```

The server seeds three cities (Bengaluru, Mumbai, Delhi) with 300
restaurants and 400 riders each. With `make run` in one terminal:

```
A=http://127.0.0.1:18142
ORDER='{"customer_id":"cust-1","restaurant_id":"blr-r0285","items":[{"item_id":"i01","qty":1}],"drop":{"lat":12.9716,"lng":77.5946}}'

# biryani near MG Road
curl -s "$A/v1/restaurants/search?city=bengaluru&lat=12.9716&lng=77.5946&q=biryani&limit=2"

# a menu (X-Cache: miss, then hit)
curl -si "$A/v1/restaurants/blr-r0285/menu" | head -5

# price the cart, then place it; the second POST is a replay
curl -s -X POST -d "$ORDER" $A/v1/quote
curl -si -X POST -H 'Idempotency-Key: k1' -d "$ORDER" $A/v1/orders | head -3
curl -si -X POST -H 'Idempotency-Key: k1' -d "$ORDER" $A/v1/orders | grep Idempotent

# the restaurant accepts and starts cooking (paid orders only, and the charge
# runs on the next tick, so wait a second); track with a long-poll
# (it answers at the next change of the order, or after at most wait_ms)
sleep 1
curl -s -X POST -d '{"prep_minutes":15}' $A/v1/restaurants/blr-r0285/orders/blr-o000001/accept
curl -s "$A/v1/orders/blr-o000001/track?customer_id=cust-1&after_version=4&wait_ms=5000"

curl -s $A/metrics | grep -E '^(orders_per_minute|rider_utilisation|eta_bias_minutes|assignment_latency_seconds_count)'
```

Sample answers from that session:

```
{"degraded":false,"results":[{"id":"blr-r0285","name":"Tandoor Biryani House","cuisines":["biryani","pizza"],"distance_km":1.24,"rating":4.9,"eta_minutes":17.9,...},{"id":"blr-r0224","name":"Spice Biryani House",...}],"stats":{"cells_scanned":378,"candidates":300,"out_of_radius":95,"closed":8,"no_match":172,"returned":2}}
{"restaurant_id":"blr-r0285","lines":[{"item_id":"i01","name":"Chicken Biryani","qty":1,"unit_price_paise":20000,"amount_paise":20000}],"subtotal_paise":20000,"packaging_paise":500,"food_tax_paise":1025,"distance_km":1.24,"surge":1,"delivery_fee_paise":2500,"delivery_tax_paise":450,"discount_paise":0,"total_paise":24475}
{"poll_after_ms":5000,"tracking":{"order_id":"blr-o000001","state":"preparing","version":4,"eta_minutes":17.8,...}}
```

Flags of `cmd/server`: `-addr`, `-window` (dispatch batch window, default
10 s so a demo moves quickly), `-tick`, `-quiet`, `-start-at` (`19:30`, or
`now` for the wall clock).

## Tests

* **Unit tests** (next to the code, `go test ./...`): geohash values,
  distances, cells within a radius, open hours past midnight, search
  filters, delivery fee, surge, taxes and coupons
  ([geo_pricing_test.go](geo_pricing_test.go)); coupon limits and
  inventory under 400 and 50 goroutines, per-customer coupons, gateway
  idempotency, the breaker, the payment timeout, the state machine and the
  outbox crash ([consistency_test.go](consistency_test.go)); the Hungarian
  assignment against brute force, forbidden pairs, the cost function,
  stacking, the menu cache (TTL, stale, coalescing, a load that panics), hot
  keys and the near-cache, the rider index (late pings, nearby, rebalance, a
  read during a move), the ETA
  model, the shedder and the token bucket
  ([dispatch_cache_test.go](dispatch_cache_test.go)); the saga, idempotent
  placement, refusals, every compensation, retries with the same key,
  giving up, the acceptance timeout, silent riders, no rider, overdue orders,
  a price that went up, the log lines and long-poll
  ([engine_test.go](engine_test.go)); routing, failover and city
  launch ([platform_test.go](platform_test.go)); the metrics text format,
  percentiles and a slow scraper ([metrics_test.go](metrics_test.go)); a
  panic in a handler, a body that never arrives and unknown paths
  ([service_test.go](service_test.go)).
* **Integration tests** (`tests/integration`, build tag `integration`):
  one order through every service over real HTTP on port 0 (with
  `/metrics` lines and JSON logs carrying `request_id`), a long-poll that
  wakes on change, the tracking rate limit, optional work shed before
  orders, waiting polls and unfinished bodies that take no slots, a shutdown
  with a waiting poll, the error codes (all but `body_timeout`, a unit test,
  and `wrong_city` and `internal`, which no request can cause here), and a
  small version of the real load run.
* **Regression tests** (`tests/regression`, build tag `regression`):
  `TestGoldenFiles` re-runs every worked example and simulation against
  the committed JSON, and named bug regressions, each named after the bug it
  keeps fixed: `TestRegression_CouponCheckThenActOverusesLimit`,
  `TestRegression_LastPortionSoldTwice`,
  `TestRegression_PaymentRetryWithNewKeyChargesTwice`,
  `TestRegression_CancelDuringInFlightChargeLeftMoneyTaken`,
  `TestRegression_ETABiasIntegratorOscillates`,
  `TestRegression_LatePingMovesRiderBack`,
  `TestRegression_FailoverWroteOffEveryBusyRider`,
  `TestRegression_HashModNMovedCitiesOnLaunch`,
  `TestRegression_CachedMenuKeptOfferingSoldOutDish`,
  `TestRegression_LateAcceptAfterWindowCookedACancelledOrder`,
  `TestRegression_SearchAtThePoleAteAllMemory`,
  `TestRegression_GatewayDownForHoursChargedOldOrders`,
  `TestRegression_ChargeLandedAfterTheRefund`,
  `TestRegression_LostFoodWentBackOnSale`,
  `TestRegression_OldLoadUndidTheSoldOutInvalidation`,
  `TestRegression_PortionCameBackButTheMenuStayedSoldOut`,
  `TestRegression_ReusedKeySwallowedAnotherOrder`,
  `TestRegression_UnreachableOrdersBlockedDispatch`,
  `TestRegression_RestartedRiderAppWasIgnored` and
  `TestRegression_OutageRejectedEveryPaidOrder`. Coupons, portions and
  payments are run the wrong way beside the right one in
  `consistency_races.json`.

Everything that involves time runs on an injected clock with fixed seeds;
the HTTP tests assert outcomes, never speed.

## Further reading

* Hector Garcia-Molina and Kenneth Salem, "Sagas" (SIGMOD 1987): long
  transactions as steps with compensations.
* Chris Richardson, microservices.io: the Saga and Transactional outbox
  patterns.
* Harold W. Kuhn, "The Hungarian method for the assignment problem"
  (1955), and James Munkres, "Algorithms for the assignment and
  transportation problems" (1957).
* Gustavo Niemeyer, geohash (2008), and Uber's H3 documentation
  (h3geo.org): two ways to cut the map into cells.
* Brandur Leach, "Implementing Stripe-like idempotency keys in Postgres"
  (2017), and Stripe's API documentation on idempotent requests.
* Marc Brooker, "Exponential Backoff And Jitter" (AWS Architecture Blog,
  2015).
* Google SRE book, chapters "Handling Overload" and "Addressing Cascading
  Failures": criticality classes and load shedding.
* The DoorDash, Swiggy, Zomato and Uber engineering blogs: public posts
  on dispatch, delivery time prediction and peak-hour scaling.
