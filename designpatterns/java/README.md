# Design patterns in Java

Fifty patterns (twenty-three classic GoF patterns and twenty-seven microservice patterns), each in its own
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
│   ├── abstractfactory/         WidgetFactory -> Light/DarkThemeFactory, LoginDialog (abstractfactory.json)
│   ├── builder/                 HttpRequest.Builder with validation in build()
│   └── prototype/               Document.deepCopy() + PrototypeRegistry
├── structural/
│   ├── adapter/                 LegacyFahrenheitSensor -> TemperatureSensor (Celsius)
│   ├── decorator/               Beverage + Milk/Sugar/Whip (decorator.json)
│   ├── facade/                  OrderFacade over Inventory, PaymentService, ShippingService
│   ├── proxy/                   CachingProxy, AccessControlProxy over SlowDataService
│   ├── bridge/                  BasicRemote/AdvancedRemote over Device (Tv, Radio) (bridge.json)
│   ├── composite/               Node, File, Directory (composite.json)
│   └── flyweight/               TreeType, TreeFactory, Tree, Forest (flyweight.json)
├── behavioral/
│   ├── strategy/                Regular/Percentage/Bulk pricing (strategy.json)
│   ├── observer/                EventBus<E> (observer.json)
│   ├── command/                 TextEditor + CommandHistory undo/redo (command.json)
│   ├── state/                   Order lifecycle, one class per state (state.json)
│   ├── chainofresponsibility/   Approver chain TeamLead -> Manager -> Director (chainofresponsibility.json)
│   ├── iterator/                Playlist iterators + lazy PaginatedIterator (iterator.json)
│   ├── mediator/                ChatRoom mediator, User colleagues (mediator.json)
│   ├── memento/                 Editor + nested Snapshot + History<S> (memento.json)
│   ├── templatemethod/          DataExporter + CsvExporter / MarkdownTableExporter (templatemethod.json)
│   ├── visitor/                 Cart items + Tax/Shipping/Weight visitors (visitor.json)
│   └── interpreter/             Tokenizer, Parser, expression tree (interpreter.json)
├── microservices/
│   ├── apigateway/              Router, ApiGateway, HttpGatewayServer (apigateway.json)
│   ├── servicediscovery/        ServiceRegistry, DiscoveryClient (servicediscovery.json)
│   ├── apicomposition/          ApiComposer, OrderDetailsComposer (apicomposition.json)
│   ├── backendforfrontend/      CatalogService, MobileBff, WebBff (backendforfrontend.json)
│   ├── pubsub/                  PubSubBroker with ack and redelivery (pubsub.json)
│   ├── circuitbreaker/          CircuitBreaker with injected clock (circuitbreaker.json)
│   ├── retry/                   RetryPolicy, exponential backoff, injected sleeper (retry.json)
│   ├── bulkhead/                Bulkhead, BulkheadRegistry, Admission (bulkhead.json)
│   ├── ratelimiter/             RateLimiter, token bucket per API key (ratelimiter.json)
│   ├── timeout/                 TimeLimiter, Deadline, SimulatedDownstream, ManualClock (timeout.json)
│   ├── fallback/                FallbackChain primary -> cache -> default (fallback.json)
│   ├── healthcheck/             HealthChecker, liveness vs readiness (healthcheck.json)
│   ├── saga/                    SagaOrchestrator with compensations (saga.json)
│   ├── outbox/                  OrderStore, OutboxRelay, IdempotentConsumer
│   ├── databaseperservice/      OrderService, CustomerService, SharedDatabase anti-pattern (databaseperservice.json)
│   ├── cqrs/                    CatalogWriteModel, CatalogProjector, ProductListView (cqrs.json)
│   ├── eventsourcing/           EventStore, BankAccount, AccountService (eventsourcing.json)
│   ├── idempotentconsumer/      IdempotentMessageConsumer, RecordFirstConsumer (idempotentconsumer.json)
│   ├── deadletterqueue/         RetryingConsumer, WorkQueue, DeadLetterQueue (deadletterqueue.json)
│   ├── sidecar/                 Sidecar, SidecarConfig, RouteMetrics (sidecar.json)
│   ├── stranglerfig/            StranglerRouter, RouteMode (stranglerfig.json)
│   ├── bluegreen/               BlueGreenDeployment, DeploymentException (bluegreen.json)
│   ├── canary/                  CanaryRelease, StableHash (FNV-1a) (canary.json)
│   ├── featureflags/            FeatureFlags, FlagDefinition, Reason (featureflags.json)
│   ├── distributedtracing/      Tracer, Span, SpanCollector, Propagation, TraceTree (distributedtracing.json)
│   ├── logaggregation/          LogLines, ServiceLogger, Aggregator, LogQuery (logaggregation.json)
│   └── correlationid/           CorrelationMiddleware, RequestContext (correlationid.json)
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
| Creational | Abstract Factory | [creational/abstractfactory](creational/abstractfactory/README.md) | themed widget families that never mix |
| Creational | Builder | [creational/builder](creational/builder/README.md) | fluent, validated, immutable HTTP request |
| Creational | Prototype | [creational/prototype](creational/prototype/README.md) | deep copies of templates, registry |
| Structural | Adapter | [structural/adapter](structural/adapter/README.md) | Fahrenheit legacy sensor behind a Celsius interface |
| Structural | Decorator | [structural/decorator](structural/decorator/README.md) | coffee add-ons stacked at run time |
| Structural | Facade | [structural/facade](structural/facade/README.md) | one call to reserve, charge and ship |
| Structural | Proxy | [structural/proxy](structural/proxy/README.md) | caching and access-control stand-ins |
| Structural | Bridge | [structural/bridge](structural/bridge/README.md) | any remote drives any device |
| Structural | Composite | [structural/composite](structural/composite/README.md) | files and directories behind one Node interface |
| Structural | Flyweight | [structural/flyweight](structural/flyweight/README.md) | shared tree types, memory saved by sharing |
| Behavioral | Strategy | [behavioral/strategy](behavioral/strategy/README.md) | interchangeable pricing rules |
| Behavioral | Observer | [behavioral/observer](behavioral/observer/README.md) | topic-based event bus |
| Behavioral | Command | [behavioral/command](behavioral/command/README.md) | undo/redo text editor |
| Behavioral | State | [behavioral/state](behavioral/state/README.md) | order lifecycle with one class per state |
| Behavioral | Chain of Responsibility | [behavioral/chainofresponsibility](behavioral/chainofresponsibility/README.md) | expense approval chain with the path walked |
| Behavioral | Iterator | [behavioral/iterator](behavioral/iterator/README.md) | playlist iterators and a lazily paged API |
| Behavioral | Mediator | [behavioral/mediator](behavioral/mediator/README.md) | chat room that routes every message |
| Behavioral | Memento | [behavioral/memento](behavioral/memento/README.md) | editor snapshots with a bounded undo history |
| Behavioral | Template Method | [behavioral/templatemethod](behavioral/templatemethod/README.md) | fixed export steps, CSV and Markdown fill them in |
| Behavioral | Visitor | [behavioral/visitor](behavioral/visitor/README.md) | tax, shipping and weight over a cart by double dispatch |
| Behavioral | Interpreter | [behavioral/interpreter](behavioral/interpreter/README.md) | arithmetic rules parsed once, evaluated per context |
| Microservices | API Gateway | [microservices/apigateway](microservices/apigateway/README.md) | longest-prefix routing, request ids, real HTTP |
| Microservices | Service Discovery | [microservices/servicediscovery](microservices/servicediscovery/README.md) | registry, heartbeats + TTL, client-side round robin |
| Microservices | API Composition | [microservices/apicomposition](microservices/apicomposition/README.md) | required/optional parts, partial responses |
| Microservices | Backend for Frontend | [microservices/backendforfrontend](microservices/backendforfrontend/README.md) | mobile vs web shaping of one catalog |
| Microservices | Publish-Subscribe | [microservices/pubsub](microservices/pubsub/README.md) | topics, wildcards, per-subscription queues, ack, redelivery |
| Microservices | Circuit Breaker | [microservices/circuitbreaker](microservices/circuitbreaker/README.md) | CLOSED / OPEN / HALF_OPEN with an injected clock |
| Microservices | Retry | [microservices/retry](microservices/retry/README.md) | capped exponential backoff, jitter hook |
| Microservices | Bulkhead | [microservices/bulkhead](microservices/bulkhead/README.md) | one pool of slots + FIFO queue per dependency |
| Microservices | Rate Limiter | [microservices/ratelimiter](microservices/ratelimiter/README.md) | token bucket per API key, integer milli-tokens, overrides |
| Microservices | Timeout | [microservices/timeout](microservices/timeout/README.md) | per-call time limiter, deadline propagation |
| Microservices | Fallback | [microservices/fallback](microservices/fallback/README.md) | primary -> last known good -> static default |
| Microservices | Health Check | [microservices/healthcheck](microservices/healthcheck/README.md) | liveness vs readiness, UP / DEGRADED / DOWN, TTL cache |
| Microservices | Saga | [microservices/saga](microservices/saga/README.md) | orchestrated steps with compensations |
| Microservices | Outbox | [microservices/outbox](microservices/outbox/README.md) | atomic order + event, relay, idempotent consumer |
| Microservices | Database per Service | [microservices/databaseperservice](microservices/databaseperservice/README.md) | private stores, credit checked through the owner's API |
| Microservices | CQRS | [microservices/cqrs](microservices/cqrs/README.md) | write model + events + projected list view |
| Microservices | Event Sourcing | [microservices/eventsourcing](microservices/eventsourcing/README.md) | replayed bank account, optimistic concurrency |
| Microservices | Idempotent Consumer | [microservices/idempotentconsumer](microservices/idempotentconsumer/README.md) | id recorded with the effect, retention window |
| Microservices | Dead Letter Queue | [microservices/deadletterqueue](microservices/deadletterqueue/README.md) | bounded retries at the tail, DLQ, redrive |
| Microservices | Sidecar | [microservices/sidecar](microservices/sidecar/README.md) | auth, request ids, one GET retry and metrics in a proxy next to the app |
| Microservices | Strangler Fig | [microservices/stranglerfig](microservices/stranglerfig/README.md) | route-by-route migration with shadow mode and rollback |
| Microservices | Blue/Green | [microservices/bluegreen](microservices/bluegreen/README.md) | idle-side deploy, health check, atomic switch, instant rollback |
| Microservices | Canary | [microservices/canary](microservices/canary/README.md) | stable FNV-1a buckets, staged rollout, automatic rollback |
| Microservices | Feature Flags | [microservices/featureflags](microservices/featureflags/README.md) | fixed rule order, kill switch, percentage rollout, reasons |
| Microservices | Distributed Tracing | [microservices/distributedtracing](microservices/distributedtracing/README.md) | spans, W3C traceparent, trace tree and critical path |
| Microservices | Log Aggregation | [microservices/logaggregation](microservices/logaggregation/README.md) | JSON + key=value lines into one record, dropped-line count, queries |
| Microservices | Correlation ID | [microservices/correlationid](microservices/correlationid/README.md) | one validated id in every log line, downstream call and response |

## Integration tests

| Test class | Patterns |
|---|---|
| `ResilientGatewayTest` | API gateway -> retry -> circuit breaker -> flaky backend (503 while open, recovery after the timeout) |
| `SagaOverFacadeSubsystemsTest` | saga steps calling the facade's inventory, payment and shipping subsystems |
| `OutboxToEventBusTest` | outbox relay -> observer `EventBus` -> idempotent consumer (relay twice, failed publish, lost ack) |
| `CommandDrivenStateMachineTest` | command objects driving the order state machine with undo/redo |
| `CoffeeOrderFlowTest` | decorator + strategy + factory method + builder in one order flow |
| `HttpGatewayTest` | gateway over real HTTP on 127.0.0.1 |
| `ThemedFileBrowserTest` | composite file tree rendered by abstract-factory widgets; an observer `EventBus` event switches the theme |
| `RemoteEventsTest` | bridge remotes (basic and advanced, TV and radio) publish device status on the observer `EventBus` |
| `ForestMapTest` | two flyweight forests share one `TreeFactory`; the map is exported as a composite file tree |
| `ChainWalkedByIteratorTest` | approval chain collected via `nextHandler()` and walked with `ForwardIterator` / `FilterIterator` |
| `ChatDraftsWithMementoTest` | chat drafts edited in the memento `Editor`, undo through `History`, rejected sends restore the draft |
| `MementoDrivenByCommandTest` | `CommandHistory` driving snapshot-based commands on the memento `Editor` |
| `CartReportExportTest` | visitor tax and shipping per item exported through the template-method CSV and Markdown exporters |
| `ExpressionRulesTest` | interpreter rules as a strategy-lesson `PricingStrategy`, and per-kind shipping rules in a new visitor |
| `ResilientRequestPathTest` | rate limiter -> bulkhead -> timeout (deadline) -> fallback; a saturated bulkhead makes readiness DEGRADED |
| `FallbackOverCircuitBreakerTest` | fallback over retry -> circuit breaker; the open breaker is a DEGRADED health component |
| `OrderFlowDataPatternsTest` | database per service -> event sourcing -> dead letter queue -> idempotent consumer -> CQRS view (duplicate and poison message, redrive) |
| `OutboxToDeadLetterQueueTest` | outbox relay -> work queue with DLQ -> idempotent consumer (lost ack, blocked customer) |
| `BffDiscoveryCompositionTest` | gateway -> mobile BFF -> service discovery -> API composition, `order.viewed` through pub/sub; one request over real HTTP on 127.0.0.1 |
| `ReleasePipelineTest` | strangler fig -> sidecar -> feature flag -> canary (automatic rollback, then 1..100 %) -> blue/green cut-over and rollback |
| `StranglerGatewayBreakerTest` | API gateway -> strangler router -> circuit breaker on the new service; 503 while open, rollback to legacy, re-migrate |
| `ObservabilityStackTest` | correlation id + tracing + log aggregation across gateway -> orders -> payments; logs by correlation id and trace id, trace tree = call graph |
| `SagaObservabilityTest` | saga steps and compensations as child spans and correlated log lines |

## Regression tests

Every one of the 42 shared fixture files is replayed case by case as dynamic tests:

| Fixture test class | Fixtures |
|---|---|
| `StructuralFixturesTest` | decorator |
| `BehavioralFixturesTest` | strategy, observer, command, state |
| `MicroservicesFixturesTest` | apigateway, circuitbreaker, retry, saga |
| `AbstractFactoryRegressionTest`, `BridgeRegressionTest`, `CompositeRegressionTest`, `FlyweightRegressionTest` | abstractfactory, bridge, composite, flyweight (each class also holds that pattern's named bugs) |
| `BehavioralGof2FixturesTest` | chainofresponsibility, iterator, mediator, memento |
| `BehavioralGof3FixturesTest` | templatemethod, visitor, interpreter |
| `MicroservicesResilienceFixturesTest` | bulkhead, ratelimiter, timeout, fallback, healthcheck |
| `MicroservicesDataFixturesTest` | databaseperservice, cqrs, eventsourcing, idempotentconsumer, deadletterqueue |
| `MicroservicesCommunicationFixturesTest` | servicediscovery, apicomposition, backendforfrontend, pubsub |
| `DeploymentFixturesTest` | sidecar, stranglerfig, bluegreen, canary, featureflags |
| `ObservabilityFixturesTest` | distributedtracing, logaggregation, correlationid |

Named bug tests guard bugs that are easy to reintroduce: `NamedBugRegressionTest` (for example
`routerPrefixMustNotMatchInsideAPathSegment` and `retryDelayDoesNotOverflowForLargeAttemptNumbers`),
`Gof2NamedBugRegressionTest`, `BehavioralGof3NamedBugRegressionTest` (CSV quote doubling,
left-associative subtraction, truncating division), `ResilienceNamedBugRegressionTest`
(`bulkheadExecuteMustReleaseItsSlotWhenTheCallFails`, `rateLimiterRetryAfterMustRoundUp`),
`MicroservicesDataBugRegressionTest` (`recordingTheIdBeforeTheEffectLosesTheEffectWhenItFails`),
`CommunicationNamedBugRegressionTest` (`heartbeatDoesNotReviveAnExpiredInstance`,
`wildcardDoesNotMatchExtraSegments`), `DeploymentBugRegressionTest` and
`ObservabilityBugRegressionTest`; the GoF group 1 bugs (for example
`channelDownFromTheFirstChannelWrapsInsteadOfReachingZero`, `cacheKeyMustNotConcatenateFields`) sit
in that group's regression classes.
