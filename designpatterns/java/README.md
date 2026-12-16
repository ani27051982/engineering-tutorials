# Design patterns in Java

Seventeen patterns (twelve classic GoF patterns and five microservice patterns), each in its own
folder with a README, Javadoc on every public type and member, and unit tests. Integration tests
combine several patterns; regression tests replay the shared golden files in
`../fixtures/regression/` that every language in this repo must match.

## Layout

```
designpatterns/java/
├── pom.xml                      Maven build (Java 21, JUnit 5, Jackson for fixtures only)
├── Makefile                     test-unit, test-integration, test-regression, test
├── creational/
│   ├── singleton/               AppConfig (lazy, thread-safe, resettable for tests)
│   ├── factorymethod/           NotificationFactory -> Email/Sms/PushNotifier
│   ├── builder/                 HttpRequest.Builder with validation in build()
│   └── prototype/               Document.deepCopy() + PrototypeRegistry
├── structural/
│   ├── adapter/                 LegacyFahrenheitSensor -> TemperatureSensor (Celsius)
│   ├── decorator/               Beverage + Milk/Sugar/Whip (decorator.json)
│   ├── facade/                  OrderFacade over Inventory, PaymentService, ShippingService
│   └── proxy/                   CachingProxy, AccessControlProxy over SlowDataService
├── behavioral/
│   ├── strategy/                Regular/Percentage/Bulk pricing (strategy.json)
│   ├── observer/                EventBus<E> (observer.json)
│   ├── command/                 TextEditor + CommandHistory undo/redo (command.json)
│   └── state/                   Order lifecycle, one class per state (state.json)
├── microservices/
│   ├── apigateway/              Router, ApiGateway, HttpGatewayServer (apigateway.json)
│   ├── circuitbreaker/          CircuitBreaker with injected clock (circuitbreaker.json)
│   ├── retry/                   RetryPolicy, exponential backoff, injected sleeper (retry.json)
│   ├── saga/                    SagaOrchestrator with compensations (saga.json)
│   └── outbox/                  OrderStore, OutboxRelay, IdempotentConsumer
└── tests/
    ├── unit/<area>/<pattern>/   one test class per pattern, @Tag("unit")
    ├── integration/             patterns working together, @Tag("integration")
    └── regression/              shared JSON fixtures + named bug tests, @Tag("regression")
```

## Prerequisites

- JDK 21
- Maven 3.9 (dependencies come from Maven Central on first run)
- `make` (or run the `mvn` commands below directly)

## Running the tests

| Command | Runs | Maven equivalent |
|---|---|---|
| `make test-unit` | one pattern at a time, edge cases and errors | `mvn -q test -Dgroups=unit` |
| `make test-integration` | several patterns together, including real HTTP on 127.0.0.1 | `mvn -q test -Dgroups=integration` |
| `make test-regression` | every case in `../fixtures/regression/*.json` + named bug tests | `mvn -q test -Dgroups=regression` |
| `make test` | all three suites in one Maven run | `mvn -q test -Dgroups='unit \| integration \| regression'` |

`-q` keeps the output quiet: no output and exit code 0 means everything passed. Drop `-q` to
see per-class counts, or read `target/surefire-reports/`. Run a single class with
`mvn test -Dtest=CircuitBreakerTest`.

## Java-specific notes

- **Visible topic folders instead of `src/main/java`.** Every language in this repo shows the same
  tree, so `pom.xml` sets `<sourceDirectory>` to the project folder (excluding `tests/**` and
  `target/**`) and `<testSourceDirectory>` to `tests/`. The package is the folder path:
  `microservices/retry/RetryPolicy.java` is `microservices.retry.RetryPolicy`; its test is
  `unit.microservices.retry.RetryPolicyTest`.
- **Suites are JUnit 5 tags**, not folders: each test class carries exactly one of `@Tag("unit")`,
  `@Tag("integration")`, `@Tag("regression")`, and Surefire filters with `-Dgroups`. Test classes
  end in `Test` so Surefire's default includes find them (`*IT` would need the Failsafe plugin).
- **The compiler is strict:** `-Xlint:all -Xdoclint:all/protected -Werror` on the lesson code, so a
  missing Javadoc on a public member fails the build.
- **Errors are unchecked exceptions** (`IllegalArgumentException` for bad arguments,
  `IllegalStateException` subclasses for operations not allowed now, plus domain exceptions such
  as `CircuitOpenException`). The fixtures' `"error"` maps to "throws".
- **Time and sleep are injected** (`LongSupplier` clocks, the `Sleeper` interface), so no test
  ever sleeps and every run is deterministic.
- **Money is `long`/`int` cents**, never `double`.
- The HTTP integration test uses only the JDK: `com.sun.net.httpserver.HttpServer` on an ephemeral
  loopback port and `java.net.http.HttpClient` with `NO_PROXY`.
- Jackson is a test-scoped dependency used only to read the JSON fixtures.

## Topics

| Area | Pattern | Code | One-line summary |
|---|---|---|---|
| Creational | Singleton | [creational/singleton](creational/singleton/README.md) | one lazily created, thread-safe instance; why it hurts tests |
| Creational | Factory Method | [creational/factorymethod](creational/factorymethod/README.md) | create notifiers by channel name |
| Creational | Builder | [creational/builder](creational/builder/README.md) | fluent, validated, immutable HTTP request |
| Creational | Prototype | [creational/prototype](creational/prototype/README.md) | deep copies of templates, registry |
| Structural | Adapter | [structural/adapter](structural/adapter/README.md) | Fahrenheit legacy sensor behind a Celsius interface |
| Structural | Decorator | [structural/decorator](structural/decorator/README.md) | coffee add-ons stacked at run time |
| Structural | Facade | [structural/facade](structural/facade/README.md) | one call to reserve, charge and ship |
| Structural | Proxy | [structural/proxy](structural/proxy/README.md) | caching and access-control stand-ins |
| Behavioral | Strategy | [behavioral/strategy](behavioral/strategy/README.md) | interchangeable pricing rules |
| Behavioral | Observer | [behavioral/observer](behavioral/observer/README.md) | topic-based event bus |
| Behavioral | Command | [behavioral/command](behavioral/command/README.md) | undo/redo text editor |
| Behavioral | State | [behavioral/state](behavioral/state/README.md) | order lifecycle with one class per state |
| Microservices | API Gateway | [microservices/apigateway](microservices/apigateway/README.md) | longest-prefix routing, request ids, real HTTP |
| Microservices | Circuit Breaker | [microservices/circuitbreaker](microservices/circuitbreaker/README.md) | CLOSED / OPEN / HALF_OPEN with an injected clock |
| Microservices | Retry | [microservices/retry](microservices/retry/README.md) | capped exponential backoff, jitter hook |
| Microservices | Saga | [microservices/saga](microservices/saga/README.md) | orchestrated steps with compensations |
| Microservices | Outbox | [microservices/outbox](microservices/outbox/README.md) | atomic order + event, relay, idempotent consumer |

## Integration tests

| Test class | Patterns |
|---|---|
| `ResilientGatewayTest` | API gateway -> retry -> circuit breaker -> flaky backend (503 while open, recovery after the timeout) |
| `SagaOverFacadeSubsystemsTest` | saga steps calling the facade's inventory, payment and shipping subsystems |
| `OutboxToEventBusTest` | outbox relay -> observer `EventBus` -> idempotent consumer (relay twice, failed publish, lost ack) |
| `CommandDrivenStateMachineTest` | command objects driving the order state machine with undo/redo |
| `CoffeeOrderFlowTest` | decorator + strategy + factory method + builder in one order flow |
| `HttpGatewayTest` | gateway over real HTTP on 127.0.0.1 |

## Regression tests

`StructuralFixturesTest` (decorator.json), `BehavioralFixturesTest` (strategy, observer, command,
state), `MicroservicesFixturesTest` (apigateway, circuitbreaker, retry, saga) replay every fixture
case as a dynamic test. `NamedBugRegressionTest` guards bugs that are easy to reintroduce, for
example `routerPrefixMustNotMatchInsideAPathSegment` and
`retryDelayDoesNotOverflowForLargeAttemptNumbers`.
