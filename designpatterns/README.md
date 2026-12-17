# Design patterns

Fifty patterns in six languages, in four categories (23 Gang-of-Four patterns and
27 microservices patterns):

| | Java | Python | Node.js | Go | Rust | R |
|---|---|---|---|---|---|---|
| Language guide | [java](java/) | [python](python/) | [nodejs](nodejs/) | [go](go/) | [rust](rust/) | [r](r/) |

## Creational (`<language>/creational/`)

| Pattern | Example in this repo | Use it when |
|---|---|---|
| `singleton` | One shared `AppConfig`, created lazily and thread-safe, with a test-only reset | exactly one instance must exist; prefer passing dependencies in where you can |
| `factorymethod` | `NotificationFactory` makes email, SMS or push notifiers by channel name | callers should not know which concrete class they get |
| `abstractfactory` | A themed widget kit: `LightThemeFactory` / `DarkThemeFactory` make a matching `Button` and `Checkbox`; `LoginDialog` builds every widget through one factory | several products must be used together and must match, and you switch the whole family at once |
| `builder` | An `HttpRequest` builder with defaults and validation in `build()` | an object has many optional parts and invalid combinations |
| `prototype` | Deep-copying a document with nested data, plus a prototype registry | copying a configured object is cheaper or clearer than building it again |

## Structural (`<language>/structural/`)

| Pattern | Example | Use it when |
|---|---|---|
| `adapter` | A legacy Fahrenheit sensor behind a Celsius `TemperatureSensor` interface | an existing class has the wrong interface |
| `decorator` | Coffee with milk, sugar and whip, each adding cost and description | you want to stack behaviour at run time without subclass explosion |
| `facade` | `OrderFacade.place_order` over inventory, payment and shipping | a subsystem is complicated and most callers need one simple entry point |
| `proxy` | A caching proxy in front of a slow data service that counts backend calls | you need to control access to an object: cache, guard or defer it |
| `bridge` | `BasicRemote` / `AdvancedRemote` over any `Device` (`Tv`, `Radio`): volume clamped 0..100, channels wrap | two dimensions vary independently and you want remotes + devices classes, not remotes x devices |
| `composite` | A file system: `File` and `Directory` share one `Node` (size, file count, find by extension, sorted indented listing; no cycles) | the data is a part-whole tree and clients should treat one item and a group alike |
| `flyweight` | A forest: `TreeType` (name, color, texture) shared through a `TreeFactory` cache; each `Tree` keeps only x, y and a reference; memory estimate | very many objects repeat the same immutable state |

## Behavioral (`<language>/behavioral/`)

| Pattern | Example | Use it when |
|---|---|---|
| `strategy` | Regular, percentage and bulk pricing, in integer cents | an algorithm varies and should be swappable |
| `observer` | An in-process event bus with subscribe, unsubscribe and publish | several parts must react to an event without the sender knowing them |
| `command` | A text editor with append and delete commands, undo and redo | you need undo, queuing or logging of actions |
| `state` | An order lifecycle NEW → PAID → SHIPPED → DELIVERED, cancel from NEW or PAID | behaviour depends on state and a big switch is getting out of hand |
| `chainofresponsibility` | Expense approval: `TeamLead` (≤ 100000 cents) → `Manager` (≤ 500000) → `Director` (≤ 2000000), else rejected, with the path walked | several handlers may take a request and the right one is decided at run time |
| `iterator` | A `Playlist` with forward, reverse and genre-filtered iterators, plus a lazy iterator over a fake paged API that counts fetches | callers must walk a collection without knowing how (or where) it is stored |
| `mediator` | A `ChatRoom` that routes broadcasts and direct messages; users never reference each other | many objects interact and the "who talks to whom" wiring has become a web |
| `memento` | An `Editor` that saves opaque `Snapshot`s into a bounded `History` undo stack | you need undo or checkpoints without exposing the object's internals |
| `templatemethod` | A data exporter: `export(rows)` fixes open → header hook → rows → footer hook → close; CSV and Markdown fill in the steps | several variants share the order of their steps and differ only in some of them |
| `visitor` | Tax, shipping and weight over a cart of books, electronics and food, by double dispatch | the element classes are stable but new operations over them keep coming |
| `interpreter` | Integer arithmetic with variables: tokenizer, recursive-descent parser, expression tree with `evaluate` and a canonical string | users or configuration write rules in a small, stable language |

## Microservices (`<language>/microservices/`)

The table is grouped by theme: communication, resilience, data and
consistency, deployment, observability.

| Pattern | Example | Use it when |
|---|---|---|
| `apigateway` | Longest-prefix routing on path segments, request ids, 404/502/503 mapping | clients should see one entry point in front of many services |
| `servicediscovery` | Registry with heartbeats and a TTL on an injected clock; client-side round robin over healthy instances | instances come and go and callers must find a live address at run time |
| `apicomposition` | Order details joined from user, orders and recommendations; a failed optional part gives a partial response with `errors` | one query needs fresh data owned by several services |
| `backendforfrontend` | One catalog service behind a mobile BFF (thumbnails, small pages) and a web BFF (full details, bigger pages, related items) | different clients need different payloads, page sizes and round trips |
| `pubsub` | Broker with topics, one queue per subscription (fan-out), `*` wildcards, poll/ack and redelivery after a visibility timeout | several services react to an event later, at their own pace, without the publisher knowing them |
| `circuitbreaker` | CLOSED, OPEN and HALF_OPEN with an injected clock | a failing dependency should fail fast instead of piling up waits |
| `retry` | Exponential backoff with a cap and an injected sleeper | failures are transient and the call is safe to repeat |
| `bulkhead` | A separate pool of call slots and a FIFO queue per downstream (`payments`, `catalog`), with active / queued / rejected counts | one slow dependency must not exhaust the threads or connections every other call needs |
| `ratelimiter` | A token bucket per API key in integer milli-tokens, `retry_after_ms` and per-key overrides, on an injected clock | each client of an API must stay within its own limit without affecting the others |
| `timeout` | A per-call time limiter and a 1000 ms request deadline whose remaining budget is passed to each downstream call | a slow dependency must not make the whole request slow, and deep calls must stop when the caller gave up |
| `fallback` | primary → last known good value (per key) → static default, each answer tagged with its source | a stale or generic answer is better than an error |
| `healthcheck` | Liveness vs readiness: critical / non-critical components, UP / DEGRADED / DOWN → 200 / 200 / 503, results cached for a TTL | an orchestrator or load balancer must know whether to restart an instance or stop sending it traffic |
| `saga` | An orchestrator that runs steps and compensates completed ones in reverse | a business transaction spans services and cannot use one database transaction |
| `outbox` | Order and event saved atomically, a relay publishes, an idempotent consumer de-duplicates | a database change and the event announcing it must never disagree |
| `databaseperservice` | Order and customer services with private stores; credit checked only through the customer service's API, plus the shared-database anti-pattern | services must change their storage independently and keep their invariants in one place |
| `cqrs` | A product catalogue: a write model emits events, a projector builds a list view by category that is stale until projected | reads and writes have very different shapes or loads |
| `eventsourcing` | A bank account rebuilt by replaying its events, appends with an expected version (optimistic concurrency) | the history matters, or several read models must be built from the same facts |
| `idempotentconsumer` | Billing that records the message id in the same transaction as the effect, with a retention window on an injected clock | a channel delivers at least once and the effect must not happen twice |
| `deadletterqueue` | A retrying consumer that moves poison messages to a DLQ with the reason and attempt count, then redrives them after a fix | some messages can never be processed as they are and must not block the rest |
| `sidecar` | A proxy next to the orders app adds a bearer token and request ids, retries a failed GET once and keeps per-route metrics; reconfigured without touching the app | every service needs the same cross-cutting concerns and they should change without redeploying the app |
| `stranglerfig` | A router in front of a legacy monolith and a new service: shadow a route (compare, legacy answers), migrate it, roll it back | a legacy system is replaced piece by piece instead of in one big-bang rewrite |
| `bluegreen` | Blue and green environments: deploy to the idle one, health-check, flip atomically, roll back instantly | releases need zero downtime and a rollback that takes one switch, not a redeploy |
| `canary` | Users split by a stable FNV-1a bucket; stages 1 → 5 → 25 → 50 → 100 %, automatic rollback above an error rate per mille | a new version should meet real traffic a little at a time, and bad versions should stop themselves |
| `featureflags` | Kill switch → allowlist → denylist → attribute rules → percentage rollout → default, with the reason for every answer | shipping code and releasing a feature must be separate steps, switchable at run time |
| `distributedtracing` | Spans with W3C `traceparent` propagation across gateway → orders → payments, a collector, and the trace tree rebuilt with durations and the critical path | you need to see where one request spent its time across several services |
| `logaggregation` | JSON and `key=value` lines from several services parsed into one record shape, bad lines counted, queries by service, level, time range and field | logs from many services must be searched in one place |
| `correlationid` | Middleware that reads or makes `X-Correlation-ID`, rejects unsafe ids, and adds it to every log line, downstream call and response | you must find every log line one request caused, in every service |

## Tests

* **Unit:** each pattern alone.
* **Integration:** gateway → retry → circuit breaker → flaky backend; a saga
  compensating through the facade's subsystems; outbox → event bus →
  idempotent consumer; commands driving the state machine with undo; factory,
  decorator and strategy in one flow; the gateway over real localhost HTTP in
  Java, Python, Node.js and Go. The newer lessons add, in every language:
  * a composite file tree drawn by abstract-factory widgets that switch theme
    on an observer event; bridge remotes publishing on the event bus;
    flyweight forests exported as a composite tree;
  * the approval chain walked with the iterators; chat drafts with memento
    undo; command history driving snapshot-based commands;
  * visitor totals exported through the template-method CSV and Markdown
    exporters; interpreter rules used as a pricing strategy and in a new visitor;
  * rate limiter → bulkhead → timeout (deadline) → fallback with a health check
    reporting the saturated bulkhead as DEGRADED; a fallback over retry →
    circuit breaker;
  * an order flow through database per service → event sourcing → dead letter
    queue → idempotent consumer → CQRS view; outbox → dead letter queue →
    idempotent consumer;
  * the gateway in front of a mobile BFF that finds services by discovery,
    composes order details and publishes `order.viewed` through pub/sub (over
    real HTTP in Java, Python, Node.js and Go);
  * a release pipeline: strangler fig → sidecar → feature flag → canary with
    automatic rollback → blue/green cut-over; the gateway in front of a
    strangler router whose new service sits behind a circuit breaker;
  * correlation id + distributed tracing + log aggregation across gateway →
    orders → payments; a saga whose steps and compensations are traced and logged.
* **Regression:** the 42 files in [`fixtures/regression`](fixtures/regression),
  shared by all six languages, plus named bug tests. Each group of lessons
  has a contract in [`contracts/`](contracts) and a reference module
  `tools/reference/designpatterns_<group>.py` that generates its fixtures.
