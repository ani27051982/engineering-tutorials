# Full systems

Author: Animesh Kumar Dubey

Eleven complete "design X" systems, each built end to end as a running service with
its requirements, architecture, data model, the hard parts in code, failure drills,
a load test and a capacity plan. They are where the rest of the section comes
together: each one uses several core lessons and patterns, and its README links to
them where they are used.

Three more full systems are the deepened core lessons: the **Uber** design is
[Ride sharing](../ride-sharing/README.md), the **YouTube** design is
[Video streaming](../video-streaming/README.md) and the **Google Drive** design is
[File storage and sync](../file-storage/README.md). Two lessons here build on a core
lesson: [Photo feed](photo-feed/README.md) on [News feed](../news-feed/README.md), and
[Messaging app](messaging-app/README.md) on [Chat app](../chat-app/README.md).

Back to [the system-design index](../README.md).

## Lessons

| Lesson | Language | Summary |
|---|---|---|
| [Parking lot](parking-lot/README.md) | Java 21 | A multi-site smart parking system: bay allocation under concurrent gates, tickets, pricing, payments, reservations and offline gates |
| [Elevator system](elevator-system/README.md) | Rust | A group controller for 8 cars on 40 floors: dispatch algorithms, faults, fire recall and a fenced controller failover |
| [Food delivery (Zomato style)](food-delivery/README.md) | Go | Search, cart and an order saga, rider dispatch, ETA learning, load shedding and partitioning by city |
| [Ticket booking (BookMyShow style)](ticket-booking/README.md) | Java 21 | Seat holds under a rush, the double-sell bug, a booking saga, offline-verified tickets and a flash sale for a million people |
| [Hotel booking](hotel-booking/README.md) | Python 3.12 | Inventory per night, the last room under contention, overbooking, channel managers and a hold, pay, confirm flow |
| [E-commerce cart and checkout](ecommerce-checkout/README.md) | Node.js 22 | Carts, promotions and tax, stock holds across warehouses, a checkout saga with an outbox, and a flash sale |
| [Photo feed (Instagram style)](photo-feed/README.md) | Python 3.12 | Uploads and a media pipeline, hybrid fan-out, ranking with a stable cursor, sharded counters and privacy at read time |
| [Messaging app (WhatsApp style)](messaging-app/README.md) | Node.js 22 | End-to-end encryption, multi-device and group keys, store-and-forward delivery, reconnect storms and capacity to 2B users |
| [Collaborative editing (Google Docs style)](collaborative-editing/README.md) | Go | OT and a CRDT for concurrent edits, sessions with presence and undo, an op log with history, and failover |
| [Distributed job scheduler](job-scheduler/README.md) | Go | Cron with daylight saving, fencing against double fires, retries, misfires, tenant fairness and DAG workflows |
| [Permission service (Google Zanzibar style)](permission-service/README.md) | Go | "Can this user open this?" with nested groups: freshness tokens, versioned answers, a group index, a lock table, a fail-closed breaker and three regions |

Every lesson has the same three images in `docs/` (`architecture.png`,
`algorithms.png` and `scaling.png`) and serves its metrics at `GET /metrics`.

## Suggested order

1. **Parking lot** and **Elevator system**: classic object-design questions, taken to many
   sites and many cars with real concurrency and failures.
2. **Hotel booking** and **Ticket booking**: selling scarce inventory exactly once, from a
   quiet night to a flash sale.
3. **E-commerce cart and checkout**: stock holds and a checkout saga across services.
4. **Food delivery**: an order saga plus real-time dispatch and tracking.
5. **Distributed job scheduler**: running every job once, on time, across many workers.
6. **Photo feed**: a read-heavy social system on top of the news feed.
7. **Messaging app**: a real-time system on top of the chat app, with end-to-end encryption.
8. **Collaborative editing**: concurrent edits to one document, the hardest consistency
   problem in this section.
9. **Permission service**: the caching lessons put together, where a stale answer lets the
   wrong person in.

Read [Ride sharing](../ride-sharing/README.md), [Video streaming](../video-streaming/README.md)
and [File storage and sync](../file-storage/README.md) alongside these for the Uber,
YouTube and Google Drive designs.

## How to run

Each lesson is a folder on its own. From the repository root:

```bash
cd system-design/full-systems/parking-lot     # or any other lesson folder
make test          # unit, integration and regression tests
make load-test     # the load test with its numbers
make run-all       # every demo, or start the server, check it answers and stop it
```

Each lesson's README has a **How to run** section with its own commands, and
[../README.md](../README.md#running-the-tests) lists the toolchain each language needs.

## Related core lessons

* [Payment system](../payment-system/README.md): idempotency, a ledger and reconciliation,
  used by every booking and checkout here.
* [Notification service](../notification-service/README.md): the confirmations, reminders
  and alerts these systems send.
* [News feed](../news-feed/README.md) and [Chat app](../chat-app/README.md): the bases of
  the photo feed and the messaging app.
* [Leader election](../leader-election/README.md) and
  [Unique ID generator](../unique-id-generator/README.md): fencing tokens and IDs used
  across these systems.
* The [Caching layers](../caching-layers/README.md) section: the change log, freshness tokens
  and shared reads that the permission service is built from.
* The [Patterns](../patterns/README.md) section: sagas, the outbox, idempotency keys and
  retries.
