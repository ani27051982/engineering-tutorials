# Design patterns

Seventeen patterns in six languages, in four categories:

| | Java | Python | Node.js | Go | Rust | R |
|---|---|---|---|---|---|---|
| Language guide | [java](java/) | [python](python/) | [nodejs](nodejs/) | [go](go/) | [rust](rust/) | [r](r/) |

## Creational (`<language>/creational/`)

| Pattern | Example in this repo | Use it when |
|---|---|---|
| `singleton` | One shared `AppConfig`, created lazily and thread-safe, with a test-only reset | exactly one instance must exist; prefer passing dependencies in where you can |
| `factorymethod` | `NotificationFactory` makes email, SMS or push notifiers by channel name | callers should not know which concrete class they get |
| `builder` | An `HttpRequest` builder with defaults and validation in `build()` | an object has many optional parts and invalid combinations |
| `prototype` | Deep-copying a document with nested data, plus a prototype registry | copying a configured object is cheaper or clearer than building it again |

## Structural (`<language>/structural/`)

| Pattern | Example | Use it when |
|---|---|---|
| `adapter` | A legacy Fahrenheit sensor behind a Celsius `TemperatureSensor` interface | an existing class has the wrong interface |
| `decorator` | Coffee with milk, sugar and whip, each adding cost and description | you want to stack behaviour at run time without subclass explosion |
| `facade` | `OrderFacade.place_order` over inventory, payment and shipping | a subsystem is complicated and most callers need one simple entry point |
| `proxy` | A caching proxy in front of a slow data service that counts backend calls | you need to control access to an object: cache, guard or defer it |

## Behavioral (`<language>/behavioral/`)

| Pattern | Example | Use it when |
|---|---|---|
| `strategy` | Regular, percentage and bulk pricing, in integer cents | an algorithm varies and should be swappable |
| `observer` | An in-process event bus with subscribe, unsubscribe and publish | several parts must react to an event without the sender knowing them |
| `command` | A text editor with append and delete commands, undo and redo | you need undo, queuing or logging of actions |
| `state` | An order lifecycle NEW → PAID → SHIPPED → DELIVERED, cancel from NEW or PAID | behaviour depends on state and a big switch is getting out of hand |

## Microservices (`<language>/microservices/`)

| Pattern | Example | Use it when |
|---|---|---|
| `apigateway` | Longest-prefix routing on path segments, request ids, 404/502/503 mapping | clients should see one entry point in front of many services |
| `circuitbreaker` | CLOSED, OPEN and HALF_OPEN with an injected clock | a failing dependency should fail fast instead of piling up waits |
| `retry` | Exponential backoff with a cap and an injected sleeper | failures are transient and the call is safe to repeat |
| `saga` | An orchestrator that runs steps and compensates completed ones in reverse | a business transaction spans services and cannot use one database transaction |
| `outbox` | Order and event saved atomically, a relay publishes, an idempotent consumer de-duplicates | a database change and the event announcing it must never disagree |

## Tests

* **Unit:** each pattern alone.
* **Integration:** gateway → retry → circuit breaker → flaky backend; a saga
  compensating through the facade's subsystems; outbox → event bus →
  idempotent consumer; commands driving the state machine with undo; factory,
  decorator and strategy in one flow; the gateway over real localhost HTTP in
  Java, Python, Node.js and Go.
* **Regression:** the files in [`fixtures/regression`](fixtures/regression),
  shared by all six languages, plus named bug tests.
