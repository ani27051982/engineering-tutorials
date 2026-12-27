# Ticket booking: seats, holds and flash sales (Java 21)

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/java--system-design-full-systems-ticket-booking.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/java.yml)

Author: Animesh Kumar Dubey

A ticketing platform in the style of BookMyShow or Ticketmaster sells
numbered seats for cinema shows, concerts and matches. Most days that is a
quiet catalogue with a booking every few seconds per city. Then a stadium
concert goes on sale: a million people arrive in the first minute for
50,000 seats, a few hundred bots arrive with them, every one of them is
looking at a seat map that changes thousands of times a second, and every
paid booking must end with exactly one valid ticket per seat. The hard
questions are about contention and fairness, not storage. Who owns a seat
between "I picked it" and "the payment went through"? What happens when
that hold expires while the bank is still asking for a one-time password?
How do you sell 50,000 seats to a million people without melting the
servers or rewarding the fastest bot? How does a gate scanner in a
basement with no signal know that a ticket is real?

This lesson answers those questions the way a senior engineer would in
a "design a ticket booking system" interview, but with working code: a
catalogue of cities, venues, screens and shows with seat maps; five
ways to hold a seat, measured against each other; seat holds with a
TTL, a reaper and the orphan seat rule; the expiry-against-payment race
with its fix; a booking saga with an idempotency key, compensations and
signed QR tickets that a gate verifies offline; cancelled bookings
whose seats are sold again; a waiting room, per-user rate limits,
priority load shedding and a seat map cache with pushed changes for
flash sales; partitioning by show with hot-show isolation; failure
injection; metrics and logs; and an HTTP service on port 18143. A
discrete-event simulation runs a full flash sale (1,000,000 people, 500
bots, 50,000 seats) through the real hold service, waiting room, rate
limiter and load shedder on a virtual clock.

There is no basic version of this system elsewhere in the repo. It builds
on several smaller lessons: [idempotency keys](../../patterns/idempotency-keys/)
(the payment step), [saga](../../patterns/saga/) (the booking flow and its
compensations), [payment system](../../payment-system/) (what sits behind
the payment provider), [rate limiting](../../rate-limiting/) (per-user and
per-IP buckets), [load shedding](../../scalability/load-shedding/)
(priority shedding at the edge) and [hot keys](../../caching-layers/hot-keys/).
The sibling [hotel booking](../hotel-booking/) lesson solves the same
"sell a scarce thing once" problem for room nights, where there are many
identical units instead of one numbered seat.

## The problem

Selling seats is easy until three things happen at once.

1. **A seat is a unique item with a long checkout.** A buyer picks seats,
   then spends seconds to minutes paying. The seat must belong to them for
   that whole time and to nobody else, and must come back if they leave.
   That is a lock with a timeout, and timeouts race with slow payments: the
   lock can run out while the money is still moving.
2. **Demand arrives as a spike, not a rate.** A popular show goes on sale
   at a known minute. Almost everybody arrives in the first seconds, reads
   the seat map, and clicks the same good seats. The system must sell
   quickly, fairly and without double selling, while most requests are
   for seats that are already gone.
3. **The proof of purchase leaves the system.** A ticket is shown at a
   gate, often with no network. It must be verifiable offline, hard to
   forge, and a refunded or screenshotted ticket should not get two people
   in.

## When to use it, and when not to

Use this design when:

* items are **unique and named** (seat E7 at 19:30 on Friday), so two
  buyers can want the same one and you need one owner per item;
* checkout is **slow** compared to the time between clicks on the same
  item, so you need a hold between "picked" and "paid";
* demand is **spiky and predictable** (on-sale times), so you can put a
  queue in front of the sale;
* entry happens at a **gate** that may be offline.

Do not use it when:

* the items are **interchangeable**: 300 general admission tickets or 40
  rooms of one type are a counter, not 300 locks. A conditional decrement
  (`UPDATE ... SET left = left - 2 WHERE left >= 2`) is simpler; see the
  [hotel booking](../hotel-booking/) lesson.
* checkout is **instant** (a saved card, a one-click purchase): a
  conditional write at purchase time may be enough without a separate
  hold.
* demand is **flat**: a waiting room only adds delay when nobody queues.
* you can **auction or draw** instead: a lottery for the right to buy
  removes the race entirely and is fairer than first come, first served
  when demand is many times supply. The waiting room here can be fed by a
  draw instead of arrival time.

### Requirements

Functional:

* Browse cities, venues, shows; see a seat map with prices and live
  availability.
* Hold 1 to 6 seats for 10 minutes; release them; refuse a selection that
  would strand a single seat.
* Book a hold: pay once even if the client retries, confirm the seats, and
  issue one signed ticket per seat. Refund if the seats could not be
  confirmed.
* Cancel a booking: revoke its tickets, refund it and put its seats back on
  sale, also when the show was sold out.
* Verify a ticket at the gate offline; sync gates later to spot duplicates
  and revoked tickets.
* For a hot show: a waiting room that admits people in order, at a pace.

Non-functional (the numbers this design is sized for, see
[back-of-the-envelope](#back-of-the-envelope)):

* **Correctness first**: no seat sold twice; no paid booking without
  tickets; no double charge; no seat stuck with a refunded booking. These are
  invariants, checked by `/audit`, by metrics that must stay at 0 and by every
  test.
* Normal days: about 15 bookings per second on average, 150 at peak; seat
  map reads at about 3,000 per second at peak.
* Flash sale: 1,000,000 people in the first minutes for 50,000 seats; the
  checkout path keeps p99 under 100 ms while browsing is shed.
* Hold p99 under 5 ms; booking p99 under 1 s excluding the payment
  provider.
* Seat maps may be up to 1 s stale (eventually consistent); the hold is
  the check.
* Availability: 99.95% for checkout; browsing may degrade first.

## Architecture

![Ticket booking architecture: buyers, bots and gate scanners; the edge with the waiting room and the HTTP API with rate limits, priority shedding and its endpoints; the catalogue, the seat map cache, the hold service partitioned by show, the booking saga and the ticket signer; inventory databases per region and the payment provider; plus the data model](docs/architecture.png)

*The picture shows the design. The counts of cities, venues, shows and
partitions are read from the golden files in
[tests/regression/golden](tests/regression/golden/); the port, limits,
lifetimes and status codes are those of the service. The code runs all of it
in one process, with one in-memory inventory database that stands for one of
the three regional ones.*

```mermaid
flowchart LR
    Buyer[Buyer app] -->|hot show| WR[Waiting room]
    WR -->|admission token| API
    Buyer --> API[HTTP API: rate limits, priority shedding]
    Bot[Bots] --> API
    API -->|browse| SM[Seat map cache: TTL 1 s + change feed]
    API --> CAT[Catalogue]
    API -->|hold| HS[Hold service: partitions by show]
    API -->|book| SAGA[Booking saga]
    HS -.->|seat changes| SM
    SM -->|rebuild| HS
    SAGA -->|extend, confirm with token, free| HS
    SAGA -->|charge with idempotency key, refund| PAY[Payment provider]
    HS -->|conditional writes: FREE to SOLD, and back for a cancel| DB[(Inventory DB per region)]
    SAGA -->|tickets| DB
    SAGA --> SIGN[Ticket signer: Ed25519]
    Buyer -->|QR in the app| Gate[Gate scanner, offline]
    Gate -.->|sync later| API
```

### High-level design: the services

| service | owns | consistency | scales by |
| --- | --- | --- | --- |
| Catalogue | cities, venues, screens and their seat layouts, shows | read-mostly; cached for minutes | replicas and a CDN |
| Seat map cache | a snapshot of each show's seat states and a change feed | eventual: at most 1 s behind (TTL), or as old as the client's last request to the change feed | replicas; one snapshot serves everybody |
| Hold service | who holds which seat until when (the "SET NX PX" store) | linearizable per show: one node owns a show's seats | partitions by show id; a hot show gets its own nodes, split by section |
| Booking saga | bookings and their state machine; idempotency keys | strong (primary database) | sharded with the inventory by region |
| Inventory database | which seats are SOLD, bookings, payments, tickets | strong, synchronous replica | one primary per region; partitioned by show inside it |
| Ticket signer | the signing key | n/a | stateless; the key in a KMS or HSM |
| Waiting room | the line for a hot show and admission tokens | per show, one owner | one per hot show |
| Payment provider | money | external; idempotent by key | external |

The core rule: **the hold service decides who may buy a seat, the
database decides who bought it, and nothing else is trusted for either.**
Seat maps, caches, the waiting room and the client's own view are all
allowed to be wrong for a moment, because every hold and every confirm is
checked against the owner of the truth.

### Data model

One database per region (the booking shard), with tables keyed by show so
that a region can later be split by show without changing keys.

| table | primary key | columns | indexes and constraints |
| --- | --- | --- | --- |
| `shows` | `show_id` | `event_id, venue_id, screen_id, city, starts_at, hot` | `(city, starts_at)` for listings |
| `show_seats` | `(show_id, seat_id)` | `status FREE or SOLD, booking_id, version` (one more with every change) | the conditional writes `UPDATE ... SET status='SOLD' WHERE status='FREE'` and, for a cancel, `UPDATE ... SET status='FREE' WHERE booking_id=? AND version=?` |
| `bookings` | `booking_id` | `user_id, show_id, seat_ids, seat_versions, amount_minor, status, hold_token, created_at` | `UNIQUE (user_id, idempotency_key)`; `(user_id, created_at)` for "my bookings" |
| `payments` | `payment_id` | `booking_id, idempotency_key, status, amount_minor, provider_ref` | `UNIQUE (idempotency_key)` |
| `tickets` | `ticket_id` | `booking_id, show_id, seat_id, payload, signature, revoked` | `UNIQUE (show_id, seat_id) WHERE NOT revoked`: one valid ticket per seat, the last line of defence |

Held seats are **not** rows in `show_seats`: holds live only in the hold
service, with a TTL. Writing every hold to the database would put the
busiest, most short-lived state in the slowest store; the hold service is
built for exactly that churn. The database learns about a seat only when
it is sold. After a hold node crash, the node reloads SOLD seats from the
database and starts with no holds (or takes over its replica's holds).

The `revoked` column is what lets a cancelled seat be sold again. The row of
the old ticket stays, because gates need its id on their revocation list, but
it no longer counts for the unique key, so one new ticket fits. MySQL has no
partial unique index; there a generated column that is NULL for revoked rows
does the same. `seat_versions` are the versions of the seat rows right after
the sale: a cancel names them, so it frees the seats of that sale and of no
later one ([deep dive 5](#deep-dive-5-a-cancelled-seat-goes-back-on-sale)).

Seat layouts are part of the catalogue: a screen has rows, each row has
blocks separated by aisles (`A 4 | 10 | 4`), and a category with a price
(SILVER, GOLD, PLATINUM). An arena has sections of rows (`S001-R01-1` is
section 1, row 1, seat 1). The [catalogue](src/main/java/com/tutorials/tickets/catalog/Catalog.java)
has four cities, nine venues and 49 shows, including the 50,000-seat
concert `shw-concert`.

### API design

All bodies are JSON. Every response carries `X-Request-Id` (the client's,
or a generated one). Money is in minor units (paise or cents). Errors are
`{"error": "..."}` (a refused hold has an `outcome` and a `detail` instead):
400 for a request that is not valid, 413 for a body over
64 KB, 429 and 503 with `Retry-After` when a request rate is too high or
load is shed, 500 for a failure nobody expected (the reason is in the log).

| method and path | what it does | answers |
| --- | --- | --- |
| `GET /cities` | the cities | 200 |
| `GET /shows?city=MUM` | shows in a city | 200, 400 unknown city |
| `GET /shows/{id}` | one show with free, held and sold counts and its hold node | 200, 404 |
| `GET /shows/{id}/seats` | the cached seat map: one string per row, `F` free, `H` held, `S` sold, plus `version` and `ageMs` | 200, 404 |
| `GET /shows/{id}/seats?since=V` | the changes since version V: `[version, seat, letter]` | 200; 410 when V is too old (the last 10,000 changes are kept) or from before a restart: fetch the whole map; 400 if V is not a number |
| `POST /waiting-room/{id}/join` `{"userId"}` | join the line of a hot show; again after `EXPIRED`, at its end | 202 with position and estimated wait; 404 for a show without a waiting room; 503 when the line is full (one million people) |
| `GET /waiting-room/{id}/status?userId=` | position, or `ADMITTED` with an `admissionToken`; `EXPIRED` when the 10 minutes are over; `SOLD_OUT`, and `WAITING` again at the same place if a cancelled seat comes back; `UNKNOWN` before joining | 200, 404 |
| `POST /holds` `{"userId","showId","seats":[...]}` | hold seats for 10 minutes; a hot show needs header `X-Admission-Token` | 201 with `holdToken`; 400 no such seat, or more than 6; 409 taken (with `conflicts`); 422 orphan; 429 over the per-person seat limit or the request rate; 403 no admission token; 503 hold node down |
| `DELETE /holds/{token}?showId=` | release a hold | 200, 404 |
| `POST /bookings` `{"userId","showId","holdToken"}` with header `Idempotency-Key` | run the booking saga | 201 confirmed with tickets; 200 and `Idempotent-Replayed: true` for a repeat; 402 card declined; 409 with only an `error`: the hold has expired, nothing was charged; 409 with a booking in state `REFUNDED`: the seats were lost after paying; 502 payment provider unavailable; 403 someone else's hold; 422 the key was already used for another hold; 400 without the key |
| `GET /bookings/{id}` with header `X-Hold-Token` | the booking, its tickets and its history | 200; 404 for an unknown id or without the hold token the booking was made with |
| `POST /bookings/{id}/cancel` with header `X-Hold-Token` | revoke the tickets, refund, put the seats back on sale | 200 with `revokedTickets`, and the same again for a repeat; 404 as above; 409 if the booking was never confirmed, or a ticket of it has been used at a gate that has synced |
| `POST /gate/verify` `{"showId","gateId","qr"}` | the offline gate check, at `atEpochSec` if given, else as if half an hour before the show; at most 200 gates per show | 200 with `verdict`, 400 |
| `POST /gate/sync` `{"showId"}` | gates report what they admitted, exchange scans and learn revocations | 200 with, per gate, `duplicates` (tickets that went in at two gates) and `revokedInside` (tickets that went in although they are cancelled) |
| `GET /nodes`, `POST /nodes/{id}/crash`, `POST /nodes/{id}/restart` | hold nodes, for failure drills | 200 |
| `POST /faults` `{"paymentDecline","paymentTimeout"}` | fault injection in the payment fake | 200, 400 for a rate outside 0 to 1 |
| `GET /audit` | the invariants: seats sold twice, confirmed without tickets, paid not confirmed, charged twice, seats stuck with a refunded booking | 200 |
| `GET /health`, `GET /metrics` | health and Prometheus text | 200 |

Why these shapes:

* The **hold token is the capability**: a booking names the token, not
  the seats, so a client cannot book seats it does not hold, and a stale
  client cannot confirm seats that someone else now holds.
* The **idempotency key is a header**, required, chosen by the client per
  checkout attempt, so a retry after a lost response returns the same
  booking instead of charging again. The key is scoped to the user.
* **409 versus 422 versus 429** tell the client what to do next: pick other
  seats, pick a different combination, or slow down.
* Seat maps are **versioned** so a client can ask for only what changed;
  410 is the signal to start over. The counters live in memory, so they start
  from the clock when the service starts: a number from before a restart is
  never reached again and cannot be mistaken for a current one.

**Who is calling?** There is no login in this lesson. The `userId` in a
request stands in for a signed-in session, and a client can write any name
there. What protects something is a secret: the random hold token to release
a hold, to book it, and later to read or cancel that booking (booking ids are
just counted, `bk-1`, `bk-2`, so knowing one proves nothing), and the
admission token for a hot show. A real service adds a login, so that customers
see their bookings on another device too. It also keeps `/nodes`, `/faults`,
`/audit`, `/metrics` and the gate endpoints on an internal network. Here they
are open, and the server listens on 127.0.0.1 only.

## How it works

![How a seat is sold once: p99 to hold a seat for five strategies under a 10,000 per second rush; the hold expiring during a slow payment with the fix and two bugs; the booking saga with its compensations and the gate verdicts; the orphan seat rule on one row](docs/algorithms.png)

*Numbers from [seat_holds.json](tests/regression/golden/seat_holds.json),
[booking_saga.json](tests/regression/golden/booking_saga.json) and
[seat_map_and_orphans.json](tests/regression/golden/seat_map_and_orphans.json).*

### Deep dive 1: how to hold a seat

There are four common ways to stop two people taking one seat. The
[contention bench](src/main/java/com/tutorials/tickets/contention/ContentionBench.java)
runs all of them on a virtual clock against the same buyers (20,000 seats
in 40 sections with Zipf popularity, so the good sections are fought over;
each buyer looks at a seat map 500 ms old and tries up to 3 times), once at
a steady 2,000 holds per second and once in a rush of 10,000 per second.
The database costs 1 ms per round trip with a pool of 32 connections and a
1 s lock timeout; the hold service costs 0.3 ms per round trip.

1. **Pessimistic locking**: `BEGIN; SELECT ... FOR UPDATE` the seat rows;
   check they are FREE; update them to HELD; `COMMIT`. Correct, but every
   buyer of a popular row queues on the row locks while holding a pooled
   connection. Locking the seats in the order the user clicked them lets
   two buyers lock E7 then E8 and E8 then E7: a **deadlock**. Always lock
   in seat order.
2. **Optimistic concurrency**: read the seats with their `version`; write
   `UPDATE ... WHERE seat IN (...) AND version = v`; if fewer rows changed,
   someone was faster; retry or tell the user. No locks held across round
   trips; a buyer can lose at commit time ("late conflict").
3. **A hold table with a unique key**: `INSERT INTO holds (show_id,
   seat_id, token, expires_at)` with `UNIQUE (show_id, seat_id)`. The
   database enforces one owner in a single statement; expired rows must be
   deleted (or the insert must replace them when expired).
4. **In-memory holds with a TTL**: a key per seat in a store like Redis,
   `SET show:seat token NX PX 600000`, which succeeds only if the key does
   not exist and expires by itself. One node owns a show, so a
   multi-seat hold is one atomic step on that node.

From `seat_holds.json`, the rush (10,000 holds per second):

| strategy | holds per second | p50 | p99 | what went wrong |
| --- | --- | --- | --- | --- |
| pessimistic, seat order | 1,765.3 | 588.7 ms | 1,001 ms | 472 requests gave up after 1 s waiting for a connection; up to 15,726 waited for one at once |
| pessimistic, click order | 1,764.3 | 585.0 ms | 1,001 ms | 465 gave up waiting for a connection, and **634 deadlocks** |
| optimistic (version check) | 1,881.3 | 1.0 ms | 2.198 ms | 91 lost at commit and retried |
| hold table (unique key) | 1,882.0 | 1.0 ms | 1.299 ms | none; 1.0 round trips per attempt |
| in-memory holds (SET NX PX) | 1,879.7 | 0.32 ms | 0.379 ms | none |

At a steady 2,000 per second every strategy has a p99 of 3 ms or less
(pessimistic 3 ms, in-memory 0.338 ms) and the click-order deadlocks drop
to 25. All five sell each seat once. "Holds per second" is capped mostly by
buyers who choose the same seats from a map that is 500 ms old, not by the
strategy: most of the 20,000 seats of the steady run are still free at its
end. The difference is who waits: the lock-based designs turn contention into
queues of connections and then timeouts, which is exactly the flash-sale
failure.

The lesson uses option 4 for holds and keeps the database for sales,
where a **conditional write** (FREE to SOLD) is the backstop. The
[hold service](src/main/java/com/tutorials/tickets/inventory/HoldService.java):

* holds **every seat or none**: a hold of E7, E8 fails with `TAKEN [E8]`
  if E8 is not free, and E7 is not left held;
* gives each hold a random **token** and an expiry (10 minutes); expired
  holds read as free at once (lazy expiry), and a **reaper** every second
  removes them and publishes the change so seat maps update;
* allows at most **6 seats per person per show** (when a hot show is split
  by section, each slice counts on its own);
* applies the **orphan seat rule** ([worked example 1](#1-seat-maps-holds-and-the-orphan-rule-seat_map_and_orphansjson));
* runs one show's seats on one node, so a multi-seat hold is a single
  synchronized step with no distributed transaction.

`manyThreadsRacingForTheSameSeatsGetExactlyOneHold` races 16 threads for
the same seats and checks that exactly one wins.

### Deep dive 2: the expiry race and the booking saga

The [booking saga](src/main/java/com/tutorials/tickets/booking/BookingService.java)
turns a hold into tickets in four steps, each with a compensation:

```mermaid
sequenceDiagram
    participant C as Client
    participant B as Booking saga
    participant H as Hold service
    participant P as Payment provider
    participant D as Inventory DB
    C->>B: POST /bookings (holdToken, Idempotency-Key)
    B->>B: same key seen? return that booking
    B->>H: extend the hold for the payment window
    B->>P: charge(key = booking id)
    alt declined
        B->>H: release the hold
    else timeout
        B->>P: retry with the same key, then ask status by key
    end
    B->>H: confirm(seats, token)
    alt token still owns the seats (or they are still free)
        H->>D: UPDATE show_seats SET SOLD WHERE status = FREE
        B->>D: insert tickets (UNIQUE show_id, seat_id)
        B-->>C: 201 CONFIRMED with signed tickets
    else someone else holds or bought them
        B->>P: refund
        B-->>C: 409 REFUNDED
    end
```

**The race.** Ana holds E7 and E8 at 0 s and starts paying at 60 s; the
hold is extended to 240 s. Her bank asks for a one-time password and she is
slow. At 240 s the hold lapses; at 270 s Ben holds the same seats and
starts paying; at 300 s Ana's payment is approved; at 320 s Ben's is. From
`booking_saga.json`:

| variant | Ana | Ben | seats sold twice |
| --- | --- | --- | --- |
| fix: confirm only if the hold token still owns the seats | REFUNDED (seats [E7, E8] are now held or sold by someone else) | CONFIRMED, 2 tickets | 0 |
| bug: confirm without the token check | CONFIRMED, 2 tickets (took the seats from Ben's live hold) | REFUNDED | 0 (the conditional write caught Ben) |
| bug: no token check, no conditional write, no unique ticket key | CONFIRMED, 2 tickets | CONFIRMED, 2 tickets | **2** (and 2 seats with two valid tickets) |

So **confirm checks the token**: if the token still owns every seat,
confirm. If the hold lapsed but every seat is still free, take them again
(`REACQUIRED`): the buyer paid and nobody else wanted them. Otherwise the
booking loses, and the saga **refunds**. The conditional write in the
database and the unique ticket key are defence in depth: the middle row
shows that without the token check the conditional write still prevents a
double sale, but takes the seats from the wrong person (Ben was inside his
hold; Ana was not).

Why not just make the hold longer than any payment? Because some payments
take minutes and you cannot bound a bank's one-time password page, and a
long hold leaves seats locked by people who walked away. The design
extends the hold once for the payment window and then handles the race
explicitly.

**The idempotency key.** A client that loses the response to `POST
/bookings` retries. The booking is keyed by `(user_id, Idempotency-Key)`,
so the retry returns the same booking (`200`, `Idempotent-Replayed:
true`). If the first request is still running, or broke off halfway, the
retry carries the booking on to its end; every step is safe to repeat. The
same key with another hold is a mistake in the client and answers `422`:
returning the old booking would look like the new seats were bought. The
payment call uses the booking id as its key, so a payment
timeout can be retried without a second charge; after the last retry the
saga asks the provider for the payment's status by key before giving up.
From `booking_saga.json`: a timeout retried with the same key took 2
attempts and made 1 charge; the same run without keys charged booking
`bk-1` twice. See [idempotency keys](../../patterns/idempotency-keys/).

**Compensations.** Declined card: release the hold (the seats are free
again at once). Payment provider down: `PAYMENT_FAILED`, no charge, hold
released. Seats lost at confirm: refund. After the seats are sold the saga
only goes forward: if the ticket signer does not answer, the booking
stays PAID and is finished by the client's retry or by a background job that
looks every second for bookings without a step for 30 seconds
(`aBookingWhoseTicketsCouldNotBeSignedIsFinishedLaterAndNotRefunded`).
Every booking ends in exactly one of CONFIRMED, PAYMENT_DECLINED,
PAYMENT_FAILED or REFUNDED, and `/audit` checks that no payment is left
charged without a confirmed booking. A customer who cancels a CONFIRMED
booking later starts a small saga of its own:
[deep dive 5](#deep-dive-5-a-cancelled-seat-goes-back-on-sale).

### Deep dive 3: tickets that a gate can check offline

A ticket is a payload (`v1|ticketId|showId|seatId|bookingId|notBefore|notAfter|keyId`)
and an **Ed25519 signature**, base64url-encoded into the QR code (158
characters in the example). The [gate verifier](src/main/java/com/tutorials/tickets/tickets/GateVerifier.java)
needs only the public key, so it works with no network:

| scan (from `booking_saga.json`) | verdict |
| --- | --- |
| a valid ticket at doors | ADMIT |
| the same ticket again at the same gate | ALREADY_SCANNED |
| payload edited to seat E9, old signature | BAD_SIGNATURE |
| signed with a key the gate does not know | UNKNOWN_KEY |
| a ticket for another show | WRONG_SHOW |
| four hours before the show | TOO_EARLY |
| two gates offline, one ticket shown at both (a shared screenshot) | g1 ADMIT, g2 ADMIT |
| after a sync, a revoked (refunded) ticket | REVOKED |

The screenshot problem is real and cannot be solved offline by a static
code: two gates that have not talked both admit it, and the next sync
reports the duplicate. Real systems narrow it with rotating codes in the
app (the code changes every few seconds, so a screenshot goes stale) and
with frequent gate syncs over the venue's local network. A gate also
downloads the revocation list when it boots.

### Deep dive 4: the flash sale

One million people for 50,000 seats means 95% of them will not get a
ticket whatever the system does. The design goal is to sell all the seats
quickly, keep the checkout path fast, keep the order fair, keep bots out,
and tell the rest quickly that it is sold out instead of letting them
click on gone seats for twenty minutes. The
[simulation](src/main/java/com/tutorials/tickets/loadtest/FlashSaleSimulation.java)
adds one defence at a time:

1. **Priority load shedding.** Every request is browse (catalogue, seat
   map), queue (waiting room) or checkout (hold, booking). When the web
   tier is busy, the [shedder](src/main/java/com/tutorials/tickets/flash/LoadShedder.java)
   drops browse first (at 50% of the in-flight limit), then queue (80%),
   and checkout last. A person who is paying is worth more than a person
   refreshing. In the service the limit is 64 requests in flight, so browsing
   is refused from 32 on, the waiting room from 51 and checkout from 64. The
   server has four times as many threads as that limit: a request must reach a
   thread before the shedder can count it, and with fewer threads the rest
   would wait unseen in a queue. See [load shedding](../../scalability/load-shedding/).
2. **Per-account and per-IP limits.** The service has a [token bucket](src/main/java/com/tutorials/tickets/flash/RateLimiter.java)
   per account (10 requests burst, 5 per second); the simulation has one per
   IP address instead (10 burst, 2 per second). Both have a seat cap per
   person (6 in the service, 4 in the simulation). Bots are fast and many,
   but they share a few IP addresses and need many accounts; limits by both
   take away their speed advantage. The simulation checks only the bots'
   addresses, because a person alone on an address never sends a burst of 10.
   In real life many people can share one address (an office, a mobile
   network), so an IP limit must be loose enough for them.
3. **A waiting room.** People who arrive before or during the sale join a
   line; the [waiting room](src/main/java/com/tutorials/tickets/flash/WaitingRoom.java)
   admits them in arrival order at a fixed pace (2,000 per second in the
   simulation, 200 in the service) with at most N shopping at once, and
   gives each an **HMAC-signed admission token** bound to the user and
   valid for 10 minutes. The hold endpoint of a hot show refuses requests
   without a valid token (403). A shopper who lets the 10 minutes pass
   is told `EXPIRED` and may join again, at the end of the line. While the
   people already inside could take
   every free seat (2.5 seats each), the room admits nobody else; it admits
   more when holds expire unbought, and while no seat is free or held it
   tells everyone still in line "sold out". A cancelled booking opens the room
   again: the next tick (every 200 ms in the service) sees the free seats, the
   people in line keep their places, and the first of them is let in.
4. **Pushed seat map changes.** A seat map cached for a few seconds shows
   seats that are already held. The [seat map cache](src/main/java/com/tutorials/tickets/flash/SeatMapCache.java)
   keeps a change feed; a client that has a map asks for the changes since
   its version. The service answers such requests (polling); it has no push
   channel. Pushing the changes over SSE or a WebSocket is modelled only in the
   simulation, with an assumed delay of 300 ms.

From `load_test.json` (1,000,000 people and 500 bots on 25 IP addresses;
60% arrive in the first seconds with a median of 3 s, the rest over
minutes; 40 web workers; seat map 2 ms, hold 1 ms, checkout 2 ms of work;
people think for 6 s and pay for 40 s at the median; 5% abandon, 3% are
declined; the orphan rule is off, so its refusals are not in the numbers):

| configuration | seats sold | 90% sold at | arrival order kept | bots' share | people shown a gone seat | checkout p99 | peak requests/s to the web tier | requests shed |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| free-for-all | 45,162 | 200 s | 46.0% | 21.5% | 463,239 | 760.6 ms | 170,342 | 3,429,833 |
| + priority shedding | 47,899 | 115 s | 62.0% | 19.3% | 533,320 | 2.0 ms | 184,113 | 3,415,838 |
| + per-account limits | 47,574 | 128 s | 58.9% | 0.6% | 534,268 | 2.0 ms | 184,981 | 3,286,565 |
| + waiting room | 49,727 | 236 s | 100.0% | 2.2% | 43,631 | 2.0 ms | 8,700 | 0 |
| + pushed seat deltas | 49,822 | 148 s | 100.0% | 2.2% | 17,773 | 2.0 ms | 6,933 | 0 |

How to read it:

* **Seats sold twice and paid bookings without tickets are 0 in every
  row.** Overload makes the sale slow and unfair; it never makes it wrong,
  because every hold and confirm goes through the hold service.
* **Free-for-all**: the web tier sheds a million checkout requests along
  with browsing, checkout p99 is 760.6 ms, and 21.5% of the seats go to
  500 bots. Only 46% of the time does the earlier of two buyers get
  served first.
* **Priority shedding** takes checkout p99 from 760.6 ms to 2.0 ms with no
  checkout shed, and sells to 90% in 115 s instead of 200 s. Browsing is
  shed instead, which is the right victim.
* **Per-account limits** (the seat cap and the buckets of the bots' addresses)
  take the bots from 19.3% of the seats to 0.6%;
  23,222 people get seats instead of 19,165.
* **The waiting room** keeps arrival order (100%), cuts the peak at the web
  tier from about 185,000 to 8,700 requests per second and the number of
  people who click a seat that is already gone from 534,268 to 43,631; it
  tells 950,534 people that the show is sold out instead of letting them try.
  The load does not vanish, it moves: up to 956,682 people stand in line at
  once, and with one status request every 5 s, as in the model, that is about
  190,000 cheap requests per second. A real waiting room answers them from a
  CDN or the edge, away from the web tier; the simulation does not count them,
  and in this lesson's server the same API answers them.
  The price: 90% sold at 236 s instead of 128 s, because admission is paced
  at 2,000 per second and admitted people take time to choose and pay.
  Seats sold rise to 49,727 because people are still in line when the holds of
  those who walked away expire after 10 minutes; without the room everybody
  has given up by then.
* **Pushed deltas** let admitted people see changes within 300 ms instead
  of 5 s; people shown a gone seat fall to 17,773 and 90% are sold at
  148 s, because fewer holds are wasted on seats that were already taken.

![Ticket booking at scale: the flash sale table for five configurations; seats sold over time; a hot show on a shared node, its own node and split in four; the failure runs](docs/scaling.png)

*Numbers from [load_test.json](tests/regression/golden/load_test.json),
[partitioning.json](tests/regression/golden/partitioning.json) and
[failures_and_consistency.json](tests/regression/golden/failures_and_consistency.json).*

### Deep dive 5: a cancelled seat goes back on sale

A cancel undoes a sale while other people want the seat, and it can break off
anywhere: the server restarts, the payment provider does not answer, the
customer presses the button twice. Four things must never happen: two valid
tickets for one seat, a seat that nobody can buy any more, money that is kept,
money that is paid back twice. The order of the steps is what prevents them:

```mermaid
sequenceDiagram
    participant C as Ana
    participant B as Booking saga
    participant D as Inventory DB
    participant P as Payment provider
    participant H as Hold service
    C->>B: POST /bookings/bk-1/cancel (X-Hold-Token)
    B->>B: status CANCELLING (from here on only forward)
    B->>D: 1. revoke the tickets
    B->>P: 2. refund (key = booking id)
    B->>H: 3. free the seats
    H->>D: UPDATE show_seats SET FREE WHERE booking_id = bk-1 AND version = that of its sale
    H->>H: seats free, Ana's seat count down, change feed
    B->>B: status REFUNDED
    B-->>C: 200 with the revoked tickets
    Note over B,H: broken off anywhere: a repeated cancel or the background job goes on from the last step
```

* **The intention first.** `CANCELLING` is written before anything else
  happens. Without it a crash after step 1 would leave a paid booking with
  dead tickets, and nobody would know that a refund is due. With it, the
  background job that finishes half-made bookings (after 30 seconds without a
  step) finishes half-made cancels too, and so does a repeated request. (The
  lesson keeps its bookings in memory, so here "breaks off" means a step that
  fails. In a real service the status is a column of `bookings`, and a new
  process finds it there after a crash.)
* **Revoke before refund.** The other way round, a crash in between leaves a
  customer with the money and a valid ticket.
* **Free the seats last.** As long as the old ticket is valid, the seat is not
  for sale. When Ben can buy the seat, Ana's ticket is already revoked, so the
  unique key on valid tickets has room for his. Freeing before the refund would
  not sell a seat twice either, and the seats would come back even while the
  payment provider is down. The lesson pays Ana first: her money should not
  wait while the seat is already earning again.
* **Every step can be repeated.** A revoked ticket stays revoked. The refund
  has the booking id as its key, so it is paid once. The seats are freed with
  the mirror image of the sale's conditional write: only if the row still
  belongs to this booking **and** still has the version its sale left behind.
  A second cancel, or one that wakes up an hour late, finds the seats free or
  sold to Ben, and changes nothing. It gets the same answer as the first.

Freeing a seat is done by the hold node that owns the show, in one step that no
hold or confirm of the same show can get between: first the database, then the
node's own copy, then the change feed. So a buyer who asks a moment too early
gets `TAKEN`, and one who asks a moment later gets the seat; there is no third
case (`cancelsBuyersAndTheBackgroundJobRaceForOneSeatWithoutBreakingAnything`).
If the node is down, the database and the change feed are enough: the node reads
the truth from the database when it is back. The seats also stop counting against Ana's limit of 6.

From `booking_saga.json`, Ana's booking and then Ben's:

```
   100.000 s  CANCELLING: revoke the tickets, refund, free the seats
   100.100 s  tickets revoked
   100.400 s  payment refunded
   100.500 s  seats [E7, E8] back on sale
   100.500 s  REFUNDED: cancelled by the user; tickets revoked [bk-1-E7, bk-1-E8]

E  FFFF FFSSFFFFFF FFFF      row E while Ana has the seats
E  FFFF FFFFFFFFFF FFFF      after the cancel; Ben: HELD, bk-2 CONFIRMED with [bk-2-E7, bk-2-E8]
```

**At the gate** there are now two signed tickets for seat E7, and the signature
cannot tell them apart: only the revocation list can.

| scan (from `booking_saga.json`) | verdict |
| --- | --- |
| Ana's old ticket at a gate that has synced since the cancel | REVOKED |
| Ben's new ticket there | ADMIT |
| Ana's old ticket at a gate that is offline since before the cancel | ADMIT |
| Ben's new ticket there | ADMIT |
| that gate syncs | reports `bk-1-E8`: admitted although cancelled |
| Ana's old ticket there after the sync | REVOKED |

* **An offline gate that has not synced yet lets the old ticket in.** It cannot
  know better. What it can never do is keep Ben out: a gate remembers ticket
  ids, not seats, and his ticket has an id of its own. If both stand in front of
  seat E7, any synced scanner settles it: Ana's code reads `REVOKED`, Ben's is
  the valid one. The sync lists such people as `revokedInside`, so staff know
  which seats to look at.
* **Go in first, cancel afterwards** would be a free show. A gate that syncs
  reports the tickets it has admitted, and a booking with a used ticket can no
  longer be cancelled (409). When the cancel and the report arrive together,
  the first one wins: either the ticket is used and paid for, or it is revoked,
  refunded and on the `revokedInside` list
  (`aTicketUsedAtTheGateAndACancelAreSettledByWhoeverComesFirst`).
* **What is missing:** a real service also stops cancels some time before the
  doors open. Then every gate that has synced once since that moment knows every
  cancelled ticket, and neither case above can happen. The service here has no
  such deadline, because its example shows have fixed dates.

**A sold-out show opens again.** The seat map and the change feed show the seats
as free, and the waiting room of a hot show lets the next people in. Two limits:
people who were let in earlier and have not held a seat yet go first (the room
counts 2.5 seats for each of them for up to 10 minutes), and somebody who saw
`SOLD_OUT` and closed the app is not told. A real service would send them a
message.

### Other parts

* **The seat map** is served from a snapshot per show, rebuilt at most
  once per TTL (1 s in the service) however many people read it. A stale
  map costs a retry, never a double sale (`staleSeatMap` in
  `failures_and_consistency.json`: the cached map shows E7 free 0.2 s after
  Ben held it; Ana's hold returns `TAKEN [E7, E8]`; with the change feed her
  map applies 2 deltas and shows them held).
* **Partitioning** is in [section 1 of Going deeper](#1-scaling-and-partitioning)
  and in [worked example 4](#4-partitioning-and-the-hot-show-partitioningjson).

## Worked examples

`make run-all` prints all of these; they are the golden files in
[tests/regression/golden](tests/regression/golden/), written by
[examples](src/main/java/com/tutorials/tickets/examples/) and checked by
`GoldenFilesTest`. Times are on virtual clocks.

### 1. Seat maps, holds and the orphan rule (`seat_map_and_orphans.json`)

Row E of a cinema screen has blocks `4 | 10 | 4` (E1 to E4, E5 to E14, E15
to E18), with E5, E10 and E11 taken. A selection is refused when it leaves a
free seat alone, with a taken seat or the end of its block on each side:

```
E7,E8 -> refused: strands E6
E6,E7 -> allowed
E8,E9 -> allowed
E12,E13 -> refused: strands E14
E13,E14 -> refused: strands E12
E2,E3 -> refused: strands E1
E1,E2 -> allowed
E3,E4 -> allowed
```

Holds and expiry (TTL 600 s, at most 6 seats per person):

```
     0.0 s  u-ana holds F7-F10: HELD h1, expires at 600.0 s
     5.0 s  u-ana asks for 3 more: LIMIT (at most 6 seats per person for this show)
     6.0 s  seat map version 4: {FREE=164, HELD=4, SOLD=0}
   599.0 s  u-ben asks for F8: TAKEN
   600.0 s  F8 status (no reaper yet): FREE (expired holds read as free)
   603.0 s  reaper removes 1 hold; change feed since version 4: 4 seats published FREE
   604.0 s  u-ben holds F8, F9: HELD h2
   604.0 s  seat map version 10: {FREE=166, HELD=2, SOLD=0}
```

### 2. Five ways to hold a seat (`seat_holds.json`)

The rush table is in [deep dive 1](#deep-dive-1-how-to-hold-a-seat). The
steady run (2,000 per second) for comparison:

| strategy | p50 | p99 | deadlocks | late conflicts | round trips per attempt |
| --- | --- | --- | --- | --- | --- |
| pessimistic, seat order | 2.0 ms | 3.0 ms | 0 | 0 | 2.19 |
| pessimistic, click order | 2.0 ms | 3.0 ms | 25 | 0 | 2.19 |
| optimistic | 1.0 ms | 2.0 ms | 0 | 24 | 1.19 |
| hold table | 1.0 ms | 1.0 ms | 0 | 0 | 1.0 |
| in-memory holds | 0.32 ms | 0.338 ms | 0 | 0 | 1.0 |

An attempt that is refused needs one round trip less, which pulls the
average down: a hold that succeeds costs 3 round trips with row locks and 2
with the version check.

### 3. The booking saga (`booking_saga.json`)

The happy path, a declined card and a payment timeout:

```
    60.000 s  booking bk-1 for [E7, E8] (50000 minor), hold h1 extended for the payment window
    62.000 s  payment approved ch_1
    62.200 s  seats [E7, E8] sold to bk-1 (hold token matched)
    62.300 s  CONFIRMED with 2 tickets

    80.000 s  booking bk-2 for [F9, F10] (50000 minor), hold h2 extended for the payment window
    85.000 s  PAYMENT_DECLINED: card declined            (row F is all free again)

    95.000 s  booking bk-3 for [J5, J6] (90000 minor), hold h3 extended for the payment window
   100.000 s  payment attempt 1 timed out; retry with the same key
   100.000 s  payment approved ch_2
   100.000 s  seats [J5, J6] sold to bk-3 (hold token matched)
   100.000 s  CONFIRMED with 2 tickets                  (1 charge for the key)
```

The ticket payload of `bk-1-E7`, then the expiry race (table in deep
dive 2) and the gate scans (table in deep dive 3), and the audit:
`bookings 3, seatsSoldTwice 0, confirmedWithoutTickets 0, paidNotConfirmed 0,
chargedTwice 0`. The last part, a cancelled booking whose seats Ben buys, is in
[deep dive 5](#deep-dive-5-a-cancelled-seat-goes-back-on-sale).

### 4. Partitioning and the hot show (`partitioning.json`)

Shows map to 64 partitions by hash, partitions to hold nodes; the concert
is pinned to its own node:

```
shw-mum-1 -> partition 6 -> hold-1
shw-del-13 -> partition 45 -> hold-3
shw-concert -> pinned -> hold-hot-1
```

Adding a fifth node moves 18 of 64 partitions: 13, its fair share, to the new
node, and 5 between the old ones to keep every node at 13 or fewer. 12 shows'
hold units move with their holds; all 192 live holds are still there
afterwards, and a seat held before the move is still `TAKEN` after it. The
example sends no requests while the units move. A live system has to pause the
moving shows for that moment, or a request in between would find an empty unit
on the new node. Splitting the concert in four by section:

```
shw-concert#0: sections 1-25 on hold-hot-1
shw-concert#1: sections 26-50 on hold-hot-2
shw-concert#2: sections 51-75 on hold-hot-3
shw-concert#3: sections 76-100 on hold-hot-4
hold across slices: CROSSES_SHARD: this show is sold by section: choose seats in one section
```

The queueing model (each hold node does one 20 µs operation at a time,
50,000 per second; the concert sends 60,000 per second for 2 s; every other
node serves 1,500 per second of cinema shows):

| placement | busiest node load | hot show p99 | other shows p99 |
| --- | --- | --- | --- |
| shared node | 1.23 | 446.04 ms | 433.46 ms |
| own node | 1.20 | 386.62 ms | 0.03 ms |
| own nodes, split in 4 by section | 0.30 | 0.06 ms | 0.03 ms |

### 5. Failures and consistency (`failures_and_consistency.json`)

A hold node crash without a replica:

```
     0.0 s  Ana, Ben and Cai hold seats of shw-mum-1 on hold-1; Ana and Ben start paying
    10.0 s  hold-1 crashes: 3 holds lost
    12.0 s  Dev asks for A1: NODE_DOWN
    20.0 s  hold-1 restarts empty; SOLD reloads from the database
    25.0 s  Eve asks for D7, D8 (Ben's seats): HELD
    26.0 s  Cai starts checkout with the old hold: 409 the hold has expired or does not exist; choose seats again
    30.0 s  Ana's payment approved: CONFIRMED (seats [C7, C8] sold to bk-1 (the hold had lapsed but the seats were still free))
    31.0 s  Ben's payment approved: REFUNDED (seats [D7, D8] are now held or sold by someone else; payment refunded)
```

With a replica, 0 holds are lost and all three buyers keep their seats. A
database failover with an **asynchronous** replica (200 ms lag) loses 3
writes: Ana's sale disappears from the new primary, Ben buys the same
seats, and **2 seats now have two valid signed tickets**, plus 1 confirmed
booking without ticket rows. With a **synchronous** replica nothing is
lost and Ben's hold is refused (`TAKEN`). A payment provider that never
answers ends in `PAYMENT_FAILED` with no charge after 3 attempts and a
status check by key; one that charges but loses its first answer ends
`CONFIRMED` with one charge.

### 6. The flash sale (`load_test.json`)

The table is in [deep dive 4](#deep-dive-4-the-flash-sale). The golden file
also has seats sold at 10 s, 30 s, 1, 2, 5, 10 and 15 minutes for every
configuration (the curves in the scaling image), seats per second, hold
attempts and refusals, requests rate-limited and people who gave up.

## Real-world examples

These are based on public descriptions and common practice; details of any
company's internal systems are not claimed.

* **Seat-lock timers**: cinema and event apps such as BookMyShow show a
  countdown while you pay; when it runs out, the seats go back on sale.
  That is the hold with a TTL in this lesson.
* **Virtual waiting rooms**: Ticketmaster's queue for big on-sales, and
  commercial products such as Queue-it and AWS's "Virtual Waiting Room on
  AWS" solution, put buyers in a line and admit them at a pace with a
  signed token, as here. SeatGeek has written publicly about building one.
* **Bot defences**: verified-fan style presales (registration before the
  sale, then a code for selected buyers), per-account purchase limits and
  rate limits by account and network are widely used. Ticketmaster has
  said publicly that bot and demand spikes on very large presales went far
  beyond its previous peaks.
* **Rotating ticket codes**: several ticketing apps show a barcode that
  changes every few seconds so that screenshots stop working, and
  scanners verify it offline with a shared secret or a public key.
* **Idempotent payments**: payment providers such as Stripe accept an
  idempotency key on charge requests so that a retry after a timeout does
  not charge twice.

## Trade-offs

| choice | gain | cost |
| --- | --- | --- |
| holds in memory, sales in the database | fast, simple holds; the slow store sees only sales | a hold node crash loses holds (unless replicated); two systems to keep in step |
| TTL holds (10 minutes) | abandoned seats come back by themselves | the expiry race with slow payments (handled by token-checked confirm and refund) |
| extend the hold once at checkout | covers most payments | seats locked longer by slow payers |
| REACQUIRED on confirm when the seats are still free | fewer refunds | a lapsed buyer can win a seat that was briefly free on the map |
| orphan seat rule | fewer unsellable single seats | some valid selections are refused (422); edge cases (wheelchair spaces, pairs) need exceptions |
| eventually consistent seat maps | one snapshot serves everyone; cheap | people click seats that are gone (refused, never sold twice) |
| pushed deltas | far fewer gone-seat clicks | a push channel per client (SSE or WebSocket) |
| waiting room | fair, bounded load, fast "sold out" | slower to sell out (paced admission); a second system to run |
| priority shedding | checkout stays fast | browsing users see 503 during the rush |
| hot show split by section | one show can use many nodes | a hold cannot cross sections |
| synchronous database replica | no lost sale on failover | higher write latency (one extra round trip) |
| cancelled seats go back on sale | no empty seats at a sold-out show; the money comes from somebody else | two signed tickets exist for one seat, and an offline gate cannot tell which is valid until it syncs |
| a cancel refunds before it frees the seats | nobody waits for money while the seat is sold again | the seats stay off sale while the payment provider is down |
| offline Ed25519 tickets | gates work with no network; forgeries fail | duplicates at two offline gates are found only at sync; revocations need a sync |
| sharding by region | a city's bookings stay close; failure isolation | a user's bookings in two regions need a fan-out read |

## Back-of-the-envelope

Assumptions for a large national platform (round numbers, not any
company's real figures):

* 10,000 cinema screens, 5 shows a day, 200 seats each: **10 million
  seats offered per day**; plus a few thousand events a week.
* 30% occupancy: 3 million seats sold a day, about 2.5 seats per booking:
  **1.2 million bookings a day = 14 per second on average**, about 150 per
  second at a weekend evening peak (10x).
* About 20 seat map views per booking: 24 million a day, **about 3,000
  per second at peak**; catalogue reads several times that, almost all
  from cache.
* Shows on sale for the next 7 days: 350,000 shows, 70 million seats.
  `show_seats` at about 60 bytes per row is **about 4 GB**, small enough
  for one primary per region.
* Live holds at any moment: a few percent of seats near show time, at most
  a few hundred thousand, **tens of MB** across all hold nodes (a seat
  state is a byte, a hold about 100 bytes).
* Tickets: 3 million a day at about 500 bytes (payload, signature,
  status) is **about 550 GB a year** before indexes; archive after the
  show.
* An Ed25519 signature takes tens of microseconds with a native library such
  as OpenSSL, and about half a millisecond with the JDK used here: about
  2,000 tickets per second on one core. The normal peak needs under 400.

The flash sale is different in kind, not just in size:

* 1,000,000 people, most in the first seconds, each refreshing every few
  seconds: **over 100,000 requests per second** at the edge (the
  simulation's free-for-all peaks at 170,342).
* 90% of the 50,000 seats sell in about 2 to 4 minutes: **a few hundred seats
  per second** (peak 3,392 per second with priority shedding), so a few
  hundred bookings and payment calls per second.
* The hot show's hold node sees every hold attempt for 50,000 seats, most
  of them refused: **tens of thousands of operations per second** on one
  show, which is why it gets its own nodes.

## Failure modes

* **Two buyers, one seat** (the classic). Prevented by one owner per show
  on the hold service, a token-checked confirm, a conditional write and a
  unique ticket key.
* **Hold expires during payment.** Confirm checks the token; reacquire if
  still free; otherwise refund (`409 REFUNDED`).
* **Client retries a booking after a lost response.** Idempotency key:
  the same booking comes back.
* **The ticket signer does not answer after the payment.** The booking stays
  PAID with its seats; the retry or the background job issues the tickets.
* **Payment provider times out.** Retry with the same key, then ask for
  status by key; never a second charge.
* **Card declined.** Release the hold at once.
* **Hold node crash.** Holds on it are lost (or kept by its replica); the
  node refuses with 503 until it restarts; its held seats are published as
  free, so clients that follow the change feed see it; sold seats reload from
  the database; in-flight bookings reacquire or refund.
* **Database failover.** With a synchronous replica, nothing lost; with an
  asynchronous one, sales in the lag window vanish and seats can be sold
  twice: do not use async replication for inventory.
* **Seat map stale.** Costs a retry; the hold is the check.
* **Thundering herd at on-sale.** Waiting room, priority shedding,
  rate limits.
* **Hostile or broken clients.** A body over 64 KB is refused; a request that
  has not arrived after 10 seconds, or an answer that is not taken after 30, is
  cut off; paths that do not exist share one metric label; rate-limit buckets
  of idle accounts are forgotten. Slow clients still occupy threads until they
  are cut off, so a proxy that buffers requests belongs in front.
* **Bots.** Per-account and per-IP limits, seat caps, the admission token
  bound to a user, and (outside this lesson) verified registration and
  challenges.
* **Hot show overloads a node and its neighbours.** Pin it to its own
  nodes; split by section.
* **Duplicate ticket at two offline gates.** Found at the next sync; rotate
  codes in the app to make screenshots useless.
* **A refunded ticket used at the gate.** Revocation list at boot and at
  every sync. A gate that has not synced admits it; the sync reports it.
* **A cancel breaks off halfway.** The booking stays `CANCELLING`; the retry or
  the background job goes on from the last step. No step does harm twice.
* **A cancel comes late, or twice, and the seat has a new owner.** The write
  that frees a seat asks for the booking and the row version of the old sale, so
  the new owner's seat is not touched.
* **A show sells out, then somebody cancels.** The seats are free on the map and
  the waiting room moves on.
* **Orphaned single seats.** The orphan rule.

## Going deeper: running it at scale

The checklist from the repo's contributing guide, item by item, with the
code and tests behind each.

### 1. Scaling and partitioning

* **Hold service by show.** A show's seats live on one node, so a hold is
  one local atomic step. [ShowRouter](src/main/java/com/tutorials/tickets/routing/ShowRouter.java)
  hashes the show id to one of **64 partitions** and assigns partitions to
  nodes (16 each on 4 nodes); `partitionsAreSpreadEvenlyAndAJoiningNodeTakesAFairShare`.
  Adding a node moves its fair share of 13 partitions, plus 5 between the old
  nodes to keep them even (18 of 64), and the hold units move with their holds
  (`rebalancingMovesUnitsWithTheirHolds`).
* **Hot shows.** A show marked hot is **pinned** to its own nodes and can
  be **split by section** (row ranges) so that several nodes serve one
  show (`aPinnedHotShowLeavesThePoolAndSplitsByRows`,
  `aSplitShowRefusesAHoldAcrossItsSlices`). The queueing numbers are in
  worked example 4: pinning protects other shows (433 ms to 0.03 ms p99),
  splitting protects the hot show itself (387 ms to 0.06 ms). The seat cap per
  person then counts per slice: with four slices one account can hold four
  times 6 seats, unless the counts move to one shared place.
* **Bookings by region.** In the design, bookings, payments and tickets are
  sharded by the show's region (`MUM` to `bookings-west`, `DEL` to
  `bookings-north`, `BLR` and `CHE` to `bookings-south`), so a city's traffic
  stays together and a regional outage stays regional. The code groups the
  bookings that way (`bookingsAreShardedByRegion` checks the names,
  `theHappyPathPaysConfirmsAndIssuesOneTicketPerSeat` a real booking); sold
  seats and tickets live in one `InventoryDb`, which stands for one regional
  database. Inside a region, every table is keyed by show and can be split
  further.
* **Read side.** The catalogue and seat maps are cached and replicated;
  one snapshot per show per TTL serves every reader.
* **Stateless edge.** The API, waiting room front end and signer scale
  horizontally; the waiting room's state (the line) is per hot show.

### 2. Consistency choices

* **Strong (linearizable per show)**: holds, confirms, sales, tickets.
  One node owns a show's holds; the database primary owns sales and cancels
  with conditional writes and a unique key.
* **Eventual**: seat maps (snapshot TTL 1 s, or the change feed, as old as
  the client's last request), catalogue, gate scan logs (until sync), "my bookings" lists
  if served from a replica.
* **What the alternative costs**, shown by tests:
  `bugConfirmWithoutTokenCheckSoldASeatTwice` (no token check, no
  conditional write and no unique ticket key: two valid tickets for one seat),
  `bugConfirmWithoutTokenCheckTookSeatsFromALiveHold` (no token check:
  the wrong buyer wins), `bugAsyncFailoverLostASaleAndSoldTheSeatAgain`
  (an async replica for inventory),
  `pushedDeltasShowFewerPeopleASeatThatIsGone` (the cost of a stale map in
  people misled, never in seats).

### 3. Failure handling

Failures are injected in the code and over HTTP (`POST /nodes/{id}/crash`,
`POST /faults`).

| failure | how detected | mitigation | test |
| --- | --- | --- | --- |
| hold expires during payment | confirm finds the token no longer owns the seats | reacquire if free, else refund (409) | `confirmChecksTheTokenReacquiresFreeSeatsAndOtherwiseLoses`, `bugConfirmWithoutTokenCheckSoldASeatTwice` |
| payment timeout | no answer within the timeout | retry with the same key, then status by key; `PAYMENT_FAILED` without a charge | `lostAnswersAreRetriedWithTheSameKeyAndChargeOnce`, `aProviderThatNeverAnswersFailsTheBookingWithoutACharge`, `bugPaymentRetryWithoutIdempotencyKeyChargedTwice` |
| card declined | provider answer | release the seats at once (402) | `aDeclinedCardReleasesTheSeats`, `declinedCardAndTimedOutPaymentEndCleanly` |
| client resends a booking | same idempotency key | return the same booking (200, `Idempotent-Replayed`); 422 if it names another hold | `theSameIdempotencyKeyReturnsTheSameBooking`, `simultaneousRequestsWithOneKeyAllGetTheBooking`, `aKeyUsedAgainForAnotherHoldIsRefused`, `holdBookReplayCancelAndScanAtTheGate` |
| the signer fails after the seats are sold | a booking without a final state for 30 s | finish it later: every step can be repeated, the own sale is recognised | `aBookingWhoseTicketsCouldNotBeSignedIsFinishedLaterAndNotRefunded`, `confirmingTheSameBookingAgainIsTheSameSaleEvenWhileTheNodeIsDown` |
| someone asks for another person's booking | the hold token does not match | 404, the same as for an unknown id | `aBookingIsReadAndCancelledOnlyWithItsHoldToken` |
| hold node crash | node marked down; holds refused with 503; `tickets_hold_node_up` 0 | replica takes over, or restart empty and reload SOLD; the lost holds are published as free; in-flight bookings reacquire or refund | `aCrashLosesHoldsAndRefusesUntilRestartButNeverLosesASale`, `aCrashPublishesTheSeatsOfTheLostHoldsAsFree`, `aReplicatedNodeKeepsItsHoldsThroughACrash`, `bugHoldNodeCrashLostHoldsUnlessReplicated`, `aCrashedHoldNodeAnswers503UntilItRestarts` |
| database failover | primary unreachable; replica promoted | synchronous replica: nothing lost | `anAsyncReplicaLosesTheLastLagWindowOnFailover`, `bugAsyncFailoverLostASaleAndSoldTheSeatAgain` |
| two buyers race | hold service refuses the second (409) | one owner per seat; unique ticket key as a backstop | `manyThreadsRacingForTheSameSeatsGetExactlyOneHold`, `theDatabaseRefusesASecondSaleAndASecondTicketForASeat`, the real HTTP run |
| lock-order deadlock (database holds) | deadlock detector aborts | lock in seat order, or do not lock rows at all | `bugClickOrderRowLocksDeadlocked` |
| the service restarts | a client asks for changes since a version from before | 410, fetch the whole map | `aSeatMapFromBeforeARestartIsTooOldWhateverItsVersion` |
| overload at on-sale | in-flight requests over limits | shed browse, then queue, then checkout; waiting room | `priorityShedsBrowsingFirstAndCheckoutLast`, `browsingIsShedFirstWhileCheckoutGoesOn`, `prioritySheddingKeepsCheckoutFastWhenBrowsingFloodsTheWebTier` |
| bots | request rates per account and IP | token buckets; seat cap; admission token bound to a user | `perAccountLimitsTakeTheSeatsAwayFromBots`, `perUserRateLimitAnswers429WithRetryAfter`, `anAdmissionTokenIsForOneUserAndExpires` |
| an admission runs out before the hold | the token's time is over | `EXPIRED`; join again at the end of the line | `aShopperWhoseAdmissionRanOutIsToldSoAndCanJoinAgainAtTheEnd` |
| hostile or broken client | body size, seconds to arrive, unknown path | 413; the connection is cut off; one metric label for all | `aBodyOverTheLimitIsRefused`, `aRequestThatNeverArrivesCompletelyIsCutOff`, `unknownPathsShareOneMetricSeries`, `aPathOfManySlashesIsAnsweredAtOnce` |
| forged or edited ticket | signature check at the gate | Ed25519 | `bugGateTrustedAnEditedTicketPayload`, `theSameSeedSignsTheSameTicketAndOtherKeysDoNotVerify` |
| refunded ticket at the gate | revocation list | sync at boot and periodically; the sync reports tickets that went in although they are cancelled | `holdBookReplayCancelAndScanAtTheGate`, `anOfflineGateAdmitsBothTicketsAndReportsTheOldOneWhenItSyncs` |
| a cancel breaks off halfway | a booking in `CANCELLING` without a step for 30 s | go on from the last step: revoke, refund, free the seats, each safe to repeat | `aCancelThatBreaksOffAfterAnyStepIsFinishedByTheBackgroundJob`, `aCancelWhoseChangeFeedFailsIsRepeatedUntilEverybodyKnows`, `aCancelWorksWhileTheHoldNodeIsDown` |
| a repeated or late cancel, the seat has a new owner | booking id and row version in the write | nothing is freed; the same answer again | `theDatabaseFreesASeatOnlyForTheSaleThatIsBeingCancelled`, `aCancelRevokesRefundsAndFreesTheSeatsForTheNextBuyer` |
| cancelled seats stay off sale | `tickets_seats_stuck`; seats sold without a confirmed booking | free the seats; one ticket per seat that is not revoked | `bugCancelledSeatsWereNeverSoldAgain`, `cancelledSeatsAreSoldAgainAndOnlyTheNewTicketOpensTheGate` |
| a cancel in a sold-out hot show | free seats at the next tick of the waiting room | `SOLD_OUT` turns into `WAITING`, places are kept | `aCancelledSeatOpensASoldOutShowAgainForThoseWhoWait`, `aSoldOutShowOpensAgainWhenABookingIsCancelled` |
| stranded single seats | orphan check on hold | refuse with 422 | `bugSingleSeatStrandedWithoutTheOrphanRule` |

### 4. Observability

[Metrics](src/main/java/com/tutorials/tickets/metrics/Metrics.java) are
counters, gauges and histograms in Prometheus text at `GET /metrics`:

* `tickets_http_requests_total{route,status}` and
  `tickets_http_request_seconds{route}` (buckets, sum, count) with
  `tickets_http_request_quantile_seconds{route,quantile}` for p50, p95 and
  p99 (`route` is one of the API's routes with `{id}` for ids, or `other`);
* `tickets_holds_total{event}` (created, refused_taken, refused_orphan,
  refused_limit, refused_node_down, released, expired, confirmed,
  reacquired, lost, lost_in_crash) and `tickets_holds_live`;
* `tickets_bookings_total{event}` (started, replays, payment_retries,
  tickets_issued, ended_confirmed, ended_payment_declined,
  ended_payment_failed, ended_refunded, cancelled, seats_freed) and
  `tickets_payments_total{result}`;
* `tickets_seats_sold` (goes down when somebody cancels) and the gauges that
  must stay **0**: `tickets_seats_sold_twice`, `tickets_paid_without_tickets`,
  `tickets_charged_twice`, `tickets_seats_stuck` (seats still sold to a
  refunded booking);
* `tickets_hold_node_up{node}`, `tickets_waiting_room{show,state}`,
  `tickets_shed_total{priority}`, `tickets_rate_limited_total`,
  `tickets_seat_map_total{result}`, `tickets_in_flight`.

Every request writes one JSON log line with `requestId` (from
`X-Request-Id` or generated), `method`, `path`, `route`, `status`,
`latencyMs` and, for bookings, `bookingId`. A 500 also has the `error`. A
hold token in a path is written as `{token}`, because it is a key to the hold
and its booking:

```
{"ts":"2026-12-18T03:59:14.540198225Z","level":"INFO","msg":"request","requestId":"req-000011","method":"GET","path":"/audit","route":"GET /audit","status":200,"latencyMs":5.588}
```

`requestIdsLogsAndMetrics` checks the header, the log lines and the
metrics; `theScrapeCountsHoldsBookingsAndTheMustBeZeroGauges` checks the
counters after a booking.

| SLI | measured by | SLO |
| --- | --- | --- |
| correctness | `tickets_seats_sold_twice`, `tickets_paid_without_tickets`, `tickets_charged_twice`, `tickets_seats_stuck`, `/audit` | always 0 |
| hold latency | `tickets_http_request_seconds{route="POST /holds"}` | p99 under 5 ms |
| booking latency (excluding the provider) | `tickets_http_request_seconds{route="POST /bookings"}` minus provider time | p99 under 1 s |
| checkout availability | non-5xx share of `POST /holds` and `POST /bookings`, 503 from shedding counted as failure | 99.95% per month |
| seat map freshness | `ageMs` of served maps | p99 under 1 s |
| refunds after lost seats | `ended_refunded` / `ended_confirmed` | under 0.5% (the expiry race is rare when the hold is extended); a customer who cancels is counted apart, as `cancelled` |
| waiting room | time from join to admission | shown to the user; alert when the estimate is badly wrong |

Alerts: **any** of the must-be-zero gauges above 0 (page at once: a seat
may be double sold, or money kept); `tickets_hold_node_up` 0 for 30 s; hold p99 over 5 ms
for 5 minutes; `tickets_shed_total{priority="checkout"}` rising (the
edge is too small even for buyers); refund ratio over 2% (holds too
short, or a payment provider slowdown); `tickets_rate_limited_total`
jumping (an attack, or limits too tight for a legitimate rush).

### 5. Load test

`make load-test` has two halves.

**(a) The flash sale on a virtual clock (deterministic).** The table in
[deep dive 4](#deep-dive-4-the-flash-sale): 1,000,000 people and 500 bots
for 50,000 seats, five configurations, throughput (seats sold, seats per
second, time to 90%), error rates (requests shed, rate-limited, people
misled), fairness (arrival order kept, bots' share), checkout p50, p95 and
p99, and the invariants. The results are the golden file
`load_test.json`, checked by `GoldenFilesTest`, and
`LoadSimulationTest` asserts the shape (shedding keeps checkout fast,
limits stop bots, the waiting room keeps order, deltas mislead fewer
people, no configuration sells a seat twice).

**(b) A real HTTP run (correctness, not speed).**
[HttpLoadRun](src/main/java/com/tutorials/tickets/loadtest/HttpLoadRun.java)
starts the real server on a free port; 8 client threads race for the seats
of four cinema shows (read a map, hold 1 to 4 adjacent seats that looked
free, release one hold in ten, book, resend one booking in ten with the
same key) and one iteration in twenty buys for the concert through its
waiting room; the payment fake declines 5% and times out 5%. It checks: no
unexpected status; no seat in two confirmed bookings; one ticket per seat;
a resent booking returns the same booking with the replay header; `/audit`
clean; `/metrics` agrees with the clients' counts.

A sample run (machine-dependent; a shared 4-core machine):

| clients | requests | seconds | req/s | p50 | p95 | p99 | holds tried (taken) | bookings (confirmed, declined, resent) | seats sold | errors | correctness |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 8 | 4,037 | 3.71 | 1,089 | 2.49 ms | 10.23 ms | 16.17 ms | 1,507 (832) | 365 (354, 11, 28) | 834 | 0 | OK |

Ten back-to-back runs on the same machine ranged from 1,212 to 2,171
requests per second (p99 3.9 to 16.7 ms), all with 0 errors and every
check passing. `HttpLoadRunTest` runs a smaller version (6 clients, 1,500
requests) in `make test`.

### 6. Capacity planning

From the back-of-the-envelope numbers and the simulation:

* **Hold nodes.** A node does about 50,000 hold operations per second (20
  µs each in the model). Normal days need a fraction of one node per
  region; run 4 per region for failure headroom with replicas. A hot show
  that sends 60,000 per second needs at least 2 nodes; 4 keep it at 30%
  load and p99 at 0.06 ms. Plan 1 node per 15,000 operations per second of
  expected peak.
* **Web tier.** Seat map 2 ms, hold 1 ms, checkout 2 ms of work: one
  worker does 500 to 1,000 requests per second. 40 workers (20,000 seat
  map requests per second) serve a waiting-room flash sale (peak 8,700
  requests per second) with headroom, and normal days easily. The status
  requests of the people in line, about 190,000 per second in that run, are not
  in this number: they need a CDN or an edge tier of their own, or a longer
  interval that the server sends along. Without the
  waiting room no affordable fleet keeps up with 170,000 requests per
  second; shed browse instead.
* **Waiting room.** Admission rate is the knob: about the number of
  buyers the checkout path can serve, times the seats they take, should
  not exceed what can be sold per second. 2,000 admitted per second with
  10,000 shopping sold 90% of the 50,000 seats in about 4 minutes.
* **Database.** About 6 writes per booking (seats, booking, payment,
  tickets). A flash sale at 400 seats per second (about 180 bookings) is
  about 1,100 writes per second on one regional primary. A normal peak of 150
  bookings per second is 900 writes, about 300 for each of the three regional
  databases: a quarter of that.
* **Payment provider.** A few hundred calls per second at a flash-sale
  peak; agree a rate limit with the provider and queue behind it rather
  than fail.

### What changes at 10x and 100x

**10x** (12 million bookings a day, several flash sales a week):

* More hold nodes per region and replicas for all of them; hot shows on
  dedicated nodes by default, split by section.
* Seat maps pushed to clients (SSE or WebSocket) for every show on sale,
  not just hot ones; a CDN for catalogue pages and seat layouts.
* The regional database split by show (the keys already allow it); tickets
  archived after the show.
* Bot defence moves earlier: registration before big sales, the waiting
  room fed by a draw instead of arrival time, device signals.

**100x** (a global platform, or a single on-sale with tens of millions of
people):

* The waiting room becomes the product: a separate, globally distributed
  service with its own CDN-hosted queue page, admission tokens checked at
  the edge, and a draw instead of a race.
* Inventory per show stays strongly consistent but is sold by section on
  many nodes; cross-section holds are dropped or done with a two-phase
  reservation.
* Multi-region active-active for browsing; inventory for a show is owned
  by one region (its home), and other regions forward holds to it.
* Ticket delivery as rotating codes with per-device keys, and gate sync
  over the venue network every few seconds.
* Payment calls through several providers with per-provider limits and a
  queue; the hold is extended while a booking waits its turn.

## API

The full table is in [API design](#api-design). Code:
[TicketHttpServer](src/main/java/com/tutorials/tickets/http/TicketHttpServer.java)
(routes, shedding, limits, request ids, logs),
[TicketPlatform](src/main/java/com/tutorials/tickets/service/TicketPlatform.java)
(wiring, the reaper and waiting room ticks, metrics) and
[TicketApplication](src/main/java/com/tutorials/tickets/TicketApplication.java)
(starts it on port 18143).

## How to run

Requirements: Java 21 and Maven 3.9. No other dependencies at run time;
JUnit 5 and Jackson for tests only.

```
make test            # unit, integration (real HTTP) and regression tests, about a minute
make golden          # rewrite tests/regression/golden/*.json from the examples
make run             # the service on http://127.0.0.1:18143
make run-all         # every worked example, then start the server, smoke-test it, stop it
make load-test       # (a) the flash sale on a virtual clock, (b) a real HTTP run; under a minute
```

With `make run` in one terminal:

```
curl -s http://127.0.0.1:18143/shows/shw-mum-1
{"id":"shw-mum-1","title":"The Last Light","city":"MUM","venue":"Mumbai Cinema 1","screen":"ven-mum-1-audi1","startsAt":"2027-01-15T10:00:00Z","seats":168,"waitingRoom":false,"holdNode":"hold-1","free":168,"held":0,"sold":0}

curl -s http://127.0.0.1:18143/shows/shw-mum-1/seats
{"showId":"shw-mum-1","version":1798373399712,"ageMs":0,"counts":{"free":168,"held":0,"sold":0},"rows":[{"row":"A","category":"SILVER","priceMinor":18000,"firstSeat":"A1","blocks":[4,10,4],"seats":"FFFFFFFFFFFFFFFFFF"},...]}

curl -s -X POST http://127.0.0.1:18143/holds -d '{"userId":"u-ana","showId":"shw-mum-1","seats":["E7","E8"]}'
{"outcome":"HELD","holdToken":"h_j49tkv-rtlmsKe07","showId":"shw-mum-1","seats":["E7","E8"],"expiresInSec":600,"detail":"held"}

curl -s -X POST http://127.0.0.1:18143/holds -d '{"userId":"u-ben","showId":"shw-mum-1","seats":["E8","E9"]}'
{"outcome":"TAKEN","conflicts":["E8"],"detail":"already taken"}

curl -s -X POST http://127.0.0.1:18143/holds -d '{"userId":"u-ben","showId":"shw-mum-1","seats":["E10"]}'
{"outcome":"ORPHAN","conflicts":["E9"],"detail":"this selection would leave seat E9 empty and alone"}

curl -s 'http://127.0.0.1:18143/shows/shw-mum-1/seats?since=1798373399712'
{"showId":"shw-mum-1","version":1798373399714,"changes":[[1798373399713,"E7","H"],[1798373399714,"E8","H"]]}

curl -s -i -X POST http://127.0.0.1:18143/bookings -H 'Idempotency-Key: ana-1' \
  -d '{"userId":"u-ana","showId":"shw-mum-1","holdToken":"h_j49tkv-rtlmsKe07"}'
HTTP/1.1 201 Created
X-request-id: req-000007
{"bookingId":"bk-1","status":"CONFIRMED","userId":"u-ana","showId":"shw-mum-1","seats":["E7","E8"],"amountMinor":50000,
 "paymentAttempts":1,"tickets":[{"ticketId":"bk-1-E7","seatId":"E7","qr":"djF8YmstMS1FN3xz..."},...],"history":[...]}

curl -s http://127.0.0.1:18143/bookings/bk-1
{"error":"no booking bk-1 for this X-Hold-Token header"}

curl -s http://127.0.0.1:18143/bookings/bk-1 -H 'X-Hold-Token: h_j49tkv-rtlmsKe07'
{"bookingId":"bk-1","status":"CONFIRMED","userId":"u-ana",...}

curl -s -X POST http://127.0.0.1:18143/holds -d '{"userId":"fan","showId":"shw-concert","seats":["S001-R01-1"]}'
{"error":"this show has a waiting room: join it and send X-Admission-Token"}

curl -s -X POST http://127.0.0.1:18143/waiting-room/shw-concert/join -d '{"userId":"fan"}'
{"showId":"shw-concert","userId":"fan","state":"WAITING","position":1,"ahead":0,"etaSec":0.0}

curl -s 'http://127.0.0.1:18143/waiting-room/shw-concert/status?userId=fan'
{"showId":"shw-concert","userId":"fan","state":"ADMITTED","position":1,"ahead":0,"etaSec":0.0,"admissionToken":"c2h3LWNvbmNlcnR8ZmFufDYwMjIxNjY1Ng.GzSJPeb-B42chdtyQgoIRQ"}

curl -s http://127.0.0.1:18143/audit
{"bookings":1,"inFlight":0,"seatsSold":2,"seatsSoldTwice":0,"confirmedWithoutTickets":0,"paidNotConfirmed":0,"chargedTwice":0,"seatsStuck":0,"ok":true}

curl -s -X POST http://127.0.0.1:18143/bookings/bk-1/cancel -H 'X-Hold-Token: h_j49tkv-rtlmsKe07'
{"bookingId":"bk-1","status":"REFUNDED","revokedTickets":["bk-1-E7","bk-1-E8"]}

curl -s http://127.0.0.1:18143/shows/shw-mum-1
{"id":"shw-mum-1",...,"free":168,"held":0,"sold":0}

curl -s http://127.0.0.1:18143/metrics | grep tickets_seats_sold
```

Hold tokens, admission tokens and the version numbers of a seat map differ per
run, so put in your own. The service keeps everything in memory, the inventory
database included: a restart starts from nothing.
The ticket signing key is derived from a fixed seed so that the examples
are reproducible; a real deployment keeps the private key in a KMS or HSM
and publishes the public key to gates.

`make run-all` runs every example, then starts the server on port 18143,
waits for `/health`, reads the seat map of `shw-mum-1`, holds E7 and E8,
books them with an idempotency key (tickets issued), resends the booking
and checks the replay header, checks `/audit` and checks that
`/metrics` reports `tickets_seats_sold_twice 0`, then stops the server. It
refuses to start if something already answers on port 18143.

## Tests

`make test` runs three JUnit 5 tags (about a minute in total, most of it
the flash-sale simulation, which runs once per JVM):

* **unit** (`tests/unit`, 67 tests): the catalogue and routing
  (partitions, pinning, splitting, region shards); the hold service (all or
  nothing, limits, expiry and the reaper, confirm with token,
  reacquire and lose, a repeated confirm, crash and replica, the change feed
  after a crash and from a split show, rebalancing, cross-slice holds,
  16 threads racing); bookings and tickets (happy path, idempotency,
  four threads with the same keys, a key reused for another hold, declines,
  timeouts, the provider that never answers, a signer that is down, the
  database backstops, async failover, signing, the gate window and scans);
  cancels (the order of the steps, a break after each of them, a repeat, seats
  that somebody else has bought since, the seat limit, a hold node that is down,
  tickets already used, and races against buyers, other cancels, the background
  job and the gate); the flash-sale tools (token bucket, priority shedder, waiting room
  order, caps, sold-out and open again after a cancel, a full line, admission tokens and what happens
  when they run out, seat map cache, change feed and restarts);
  the simulation and contention bench (determinism, no double sale);
  metrics and JSON.
* **integration** (`tests/integration`, real HTTP on a free port):
  `HttpApiTest` (health and catalogue, seat map and deltas; hold, book,
  replay, cancel, gate verify and revocation; cancelled seats sold again, with
  the old ticket refused and the new one accepted; a sold-out concert that opens
  again; a booking only for the owner of
  its hold token; release; the seat cap; declined and timed out payments; the
  waiting room and admission token; a crashed hold node; per-user 429 with
  `Retry-After`; browsing shed while a hold still answers; bodies that are too
  large or never arrive, unknown paths, unexpected errors; request ids, JSON
  logs and metrics) and
  `HttpLoadRunTest` (the real HTTP load run, correctness only).
* **regression** (`tests/regression`): `GoldenFilesTest` compares every
  worked example with its golden JSON; `LoadSimulationTest` checks the
  shape of the flash sale; `BugRegressionTest` keeps one test per bug,
  each showing the bug and the fix:
  `bugConfirmWithoutTokenCheckSoldASeatTwice`,
  `bugConfirmWithoutTokenCheckTookSeatsFromALiveHold`,
  `bugPaymentRetryWithoutIdempotencyKeyChargedTwice`,
  `bugAsyncFailoverLostASaleAndSoldTheSeatAgain`,
  `bugCancelledSeatsWereNeverSoldAgain`,
  `bugClickOrderRowLocksDeadlocked`,
  `bugSingleSeatStrandedWithoutTheOrphanRule`,
  `bugGateTrustedAnEditedTicketPayload`,
  `bugHoldNodeCrashLostHoldsUnlessReplicated`.

Every simulation and example uses virtual clocks and fixed seeds; no test
asserts wall-clock speed.

## Further reading

* Martin Kleppmann, *Designing Data-Intensive Applications*, chapter 7
  (transactions, lost updates and write skew) and chapter 9 (linearizability).
* Martin Kleppmann, "How to do distributed locking" (2016): why a lock
  with a TTL needs a fencing check at the resource, which is the token check
  at confirm here.
* Redis documentation, `SET` with `NX` and `PX`: the hold primitive.
* Hector Garcia-Molina and Kenneth Salem, "Sagas" (SIGMOD 1987).
* Stripe, "Designing robust and predictable APIs with idempotency" and the
  idempotent requests documentation.
* RFC 8032, Edwards-Curve Digital Signature Algorithm (Ed25519).
* AWS Solutions, "Virtual Waiting Room on AWS": a reference design for the
  waiting room.
* In this repo: [idempotency keys](../../patterns/idempotency-keys/),
  [saga](../../patterns/saga/), [payment system](../../payment-system/),
  [rate limiting](../../rate-limiting/),
  [load shedding](../../scalability/load-shedding/),
  [hot keys](../../caching-layers/hot-keys/) and
  [hotel booking](../hotel-booking/).
