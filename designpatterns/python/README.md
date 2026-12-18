# Design patterns in Python

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/python--designpatterns-python.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/python.yml)

Fifty patterns, each in its own folder with commented code, a README and
tests: twenty-three classic creational, structural and behavioral patterns,
plus twenty-seven microservice patterns implemented in-process so every
behaviour is deterministic (time and sleeping are always injected).

The same folders exist in every language of this repo (`../java`, `../go`, ...),
and all of them pass the shared golden cases in `../fixtures/regression/`.

## Layout

```text
designpatterns/python/
├── creational/
│   ├── singleton/        app_config.py        AppConfig (lazy, thread-safe)
│   ├── factorymethod/    notification_factory.py
│   ├── abstractfactory/  widgets.py           WidgetFactory, Light/DarkThemeFactory, LoginDialog
│   ├── builder/          http_request.py      HttpRequestBuilder -> HttpRequest
│   └── prototype/        document.py          Document.clone, PrototypeRegistry
├── structural/
│   ├── adapter/          temperature.py       Fahrenheit sensor -> Celsius interface
│   ├── decorator/        coffee.py            Beverage + Milk/Sugar/Whip
│   ├── facade/           order_facade.py      OrderFacade over inventory/payment/shipping
│   ├── proxy/            data_service.py      CachingProxy, AccessControlProxy
│   ├── bridge/           remote.py            BasicRemote/AdvancedRemote over Tv, Radio
│   ├── composite/        filesystem.py        Node, File, Directory
│   └── flyweight/        forest.py            TreeType, TreeFactory, Tree, Forest
├── behavioral/
│   ├── strategy/         pricing.py           regular / percentage / bulk pricing
│   ├── observer/         event_bus.py         EventBus (topic pub/sub)
│   ├── command/          editor.py            undo/redo text editor
│   ├── state/            order_state.py       order lifecycle, one class per state
│   ├── chainofresponsibility/ approval.py  expense approval chain
│   ├── iterator/         playlist.py          playlist iterators, lazy paged API
│   ├── mediator/         chat_room.py         chat room mediator
│   ├── memento/          editor.py            editor snapshots, bounded History
│   ├── templatemethod/   exporter.py          DataExporter, CSV and Markdown exporters
│   ├── visitor/          cart.py              cart items + tax / shipping / weight visitors
│   └── interpreter/      expression.py        tokenizer, parser, expression tree
├── microservices/
│   ├── apigateway/       gateway.py, http_server.py
│   ├── servicediscovery/ service_discovery.py
│   ├── apicomposition/   api_composition.py
│   ├── backendforfrontend/ bff.py
│   ├── pubsub/           pubsub.py
│   ├── circuitbreaker/   circuit_breaker.py
│   ├── retry/            retry_policy.py
│   ├── bulkhead/         bulkhead.py
│   ├── ratelimiter/      rate_limiter.py
│   ├── timeout/          timeout.py
│   ├── fallback/         fallback.py
│   ├── healthcheck/      health_check.py
│   ├── saga/             saga.py
│   ├── outbox/           outbox.py
│   ├── databaseperservice/ services.py
│   ├── cqrs/             catalog.py
│   ├── eventsourcing/    bank_account.py
│   ├── idempotentconsumer/ consumer.py
│   ├── deadletterqueue/  dead_letter_queue.py
│   ├── sidecar/          sidecar.py
│   ├── stranglerfig/     strangler_router.py
│   ├── bluegreen/        blue_green.py
│   ├── canary/           canary_release.py, stable_hash.py
│   ├── featureflags/     feature_flags.py
│   ├── distributedtracing/ tracing.py
│   ├── logaggregation/   log_aggregation.py
│   └── correlationid/    correlation_id.py
├── tests/
│   ├── unit/             one file per pattern            (marker: unit)
│   ├── integration/      patterns working together       (marker: integration)
│   ├── regression/       shared fixtures + named bugs    (marker: regression)
│   ├── conftest.py       fails collection if a test's marker != its folder
│   ├── fixture_loader.py reads ../fixtures/regression/<name>.json
│   └── helpers.py        FakeClock
├── pyproject.toml        pytest config (pythonpath ".", strict markers)
├── requirements-dev.txt  pytest
└── Makefile
```

Every topic folder is a package: `__init__.py` re-exports the public API, so
`from behavioral.strategy import Checkout` works from this folder.

## Prerequisites

- Python 3.11 or newer (the code uses `enum.StrEnum`, added in 3.11). CI uses 3.12.
- pytest: `python3 -m pip install -r requirements-dev.txt`

The tutorial code itself uses only the standard library.

## Running the tests

Run from this folder:

```sh
make test-unit          # one pattern at a time, edge cases and error paths
make test-integration   # several patterns together, incl. real HTTP on localhost
make test-regression    # every case in ../fixtures/regression/*.json + named bug tests
make test               # all three
```

Each target is `python3 -m pytest -m <marker>`; use `PYTHON=python3.12 make test`
to pick an interpreter. A single file or test:

```sh
python3 -m pytest tests/unit/test_retry.py -v
python3 -m pytest -k "half_open" -v
```

## Running the lessons

Every lesson's main module ends with a `main()` demo and an
`if __name__ == "__main__":` guard, so you can run one lesson on its own. It
prints a heading and one line per step: the main operations, an edge case and
an error path. Run it from this folder with its dotted module name (each lesson
README has the exact command under "How to run"):

```sh
python3 -m creational.builder.http_request
python3 -m microservices.circuitbreaker.circuit_breaker
```

Run every demo in turn (stops at the first failure):

```sh
make run-all
```

Python prints a `RuntimeWarning: '...' found in sys.modules after import of
package ...` before a demo run with `-m`: the lesson package's `__init__.py`
re-exports the module, so it is imported once before it runs again as
`__main__`. It is harmless here because each demo only uses its own module;
`make run-all` hides it with `-W "ignore::RuntimeWarning:runpy"`, and so can
you. Importing a lesson (as the tests do) never runs its demo, and
`tests/unit/test_main_programs.py` runs every demo and fails if a lesson folder
has none.

## Python-specific notes

- **Markers, not folders, select a suite.** Every test file sets
  `pytestmark = pytest.mark.unit` (or `integration` / `regression`).
  `--strict-markers` rejects typos, and `tests/conftest.py` fails the run if a
  test's marker does not match its folder, so no test can silently drop out of
  `make test`.
- **Interfaces** are `typing.Protocol` where any object with the right methods
  should fit (structural typing: `TemperatureSensor`, `DataService`, `Command`)
  and `abc.ABC` where subclasses share code (`Notifier`, `Beverage`).
- **Money is integer cents** and time is integer milliseconds, as in every
  fixture. No floats near money.
- **Injected time.** Circuit breaker, caching proxy, retry, rate limiter,
  timeout, health check and the other time-based microservice lessons take a
  `clock` or `sleeper` callable; tests pass `tests.helpers.FakeClock` or `list.append`.
- **Errors** are exceptions with specific types (`InvalidTransitionError`,
  `UnknownChannelError`, ...), usually subclassing a built-in such as
  `ValueError` or `LookupError` so generic handlers still work. The fixture
  value `"error"` maps to "raises".
- The code type-checks with `mypy --strict` and is formatted to 120 columns.
- `make clean` removes `__pycache__` and `.pytest_cache` (also in `.gitignore`).

## Topics

| Area | Pattern | Code | Lesson |
|---|---|---|---|
| Creational | Singleton | [app_config.py](creational/singleton/app_config.py) | [README](creational/singleton/README.md) |
| Creational | Factory Method | [notification_factory.py](creational/factorymethod/notification_factory.py) | [README](creational/factorymethod/README.md) |
| Creational | Abstract Factory | [widgets.py](creational/abstractfactory/widgets.py) | [README](creational/abstractfactory/README.md) |
| Creational | Builder | [http_request.py](creational/builder/http_request.py) | [README](creational/builder/README.md) |
| Creational | Prototype | [document.py](creational/prototype/document.py) | [README](creational/prototype/README.md) |
| Structural | Adapter | [temperature.py](structural/adapter/temperature.py) | [README](structural/adapter/README.md) |
| Structural | Decorator | [coffee.py](structural/decorator/coffee.py) | [README](structural/decorator/README.md) |
| Structural | Facade | [order_facade.py](structural/facade/order_facade.py) | [README](structural/facade/README.md) |
| Structural | Proxy | [data_service.py](structural/proxy/data_service.py) | [README](structural/proxy/README.md) |
| Structural | Bridge | [remote.py](structural/bridge/remote.py) | [README](structural/bridge/README.md) |
| Structural | Composite | [filesystem.py](structural/composite/filesystem.py) | [README](structural/composite/README.md) |
| Structural | Flyweight | [forest.py](structural/flyweight/forest.py) | [README](structural/flyweight/README.md) |
| Behavioral | Strategy | [pricing.py](behavioral/strategy/pricing.py) | [README](behavioral/strategy/README.md) |
| Behavioral | Observer | [event_bus.py](behavioral/observer/event_bus.py) | [README](behavioral/observer/README.md) |
| Behavioral | Command | [editor.py](behavioral/command/editor.py) | [README](behavioral/command/README.md) |
| Behavioral | State | [order_state.py](behavioral/state/order_state.py) | [README](behavioral/state/README.md) |
| Behavioral | Chain of Responsibility | [approval.py](behavioral/chainofresponsibility/approval.py) | [README](behavioral/chainofresponsibility/README.md) |
| Behavioral | Iterator | [playlist.py](behavioral/iterator/playlist.py) | [README](behavioral/iterator/README.md) |
| Behavioral | Mediator | [chat_room.py](behavioral/mediator/chat_room.py) | [README](behavioral/mediator/README.md) |
| Behavioral | Memento | [editor.py](behavioral/memento/editor.py) | [README](behavioral/memento/README.md) |
| Behavioral | Template Method | [exporter.py](behavioral/templatemethod/exporter.py) | [README](behavioral/templatemethod/README.md) |
| Behavioral | Visitor | [cart.py](behavioral/visitor/cart.py) | [README](behavioral/visitor/README.md) |
| Behavioral | Interpreter | [expression.py](behavioral/interpreter/expression.py) | [README](behavioral/interpreter/README.md) |
| Microservices | API Gateway | [gateway.py](microservices/apigateway/gateway.py) | [README](microservices/apigateway/README.md) |
| Microservices | Service Discovery | [service_discovery.py](microservices/servicediscovery/service_discovery.py) | [README](microservices/servicediscovery/README.md) |
| Microservices | API Composition | [api_composition.py](microservices/apicomposition/api_composition.py) | [README](microservices/apicomposition/README.md) |
| Microservices | Backend for Frontend | [bff.py](microservices/backendforfrontend/bff.py) | [README](microservices/backendforfrontend/README.md) |
| Microservices | Publish-Subscribe | [pubsub.py](microservices/pubsub/pubsub.py) | [README](microservices/pubsub/README.md) |
| Microservices | Circuit Breaker | [circuit_breaker.py](microservices/circuitbreaker/circuit_breaker.py) | [README](microservices/circuitbreaker/README.md) |
| Microservices | Retry | [retry_policy.py](microservices/retry/retry_policy.py) | [README](microservices/retry/README.md) |
| Microservices | Bulkhead | [bulkhead.py](microservices/bulkhead/bulkhead.py) | [README](microservices/bulkhead/README.md) |
| Microservices | Rate Limiter | [rate_limiter.py](microservices/ratelimiter/rate_limiter.py) | [README](microservices/ratelimiter/README.md) |
| Microservices | Timeout | [timeout.py](microservices/timeout/timeout.py) | [README](microservices/timeout/README.md) |
| Microservices | Fallback | [fallback.py](microservices/fallback/fallback.py) | [README](microservices/fallback/README.md) |
| Microservices | Health Check | [health_check.py](microservices/healthcheck/health_check.py) | [README](microservices/healthcheck/README.md) |
| Microservices | Saga | [saga.py](microservices/saga/saga.py) | [README](microservices/saga/README.md) |
| Microservices | Transactional Outbox | [outbox.py](microservices/outbox/outbox.py) | [README](microservices/outbox/README.md) |
| Microservices | Database per Service | [services.py](microservices/databaseperservice/services.py) | [README](microservices/databaseperservice/README.md) |
| Microservices | CQRS | [catalog.py](microservices/cqrs/catalog.py) | [README](microservices/cqrs/README.md) |
| Microservices | Event Sourcing | [bank_account.py](microservices/eventsourcing/bank_account.py) | [README](microservices/eventsourcing/README.md) |
| Microservices | Idempotent Consumer | [consumer.py](microservices/idempotentconsumer/consumer.py) | [README](microservices/idempotentconsumer/README.md) |
| Microservices | Dead Letter Queue | [dead_letter_queue.py](microservices/deadletterqueue/dead_letter_queue.py) | [README](microservices/deadletterqueue/README.md) |
| Microservices | Sidecar | [sidecar.py](microservices/sidecar/sidecar.py) | [README](microservices/sidecar/README.md) |
| Microservices | Strangler Fig | [strangler_router.py](microservices/stranglerfig/strangler_router.py) | [README](microservices/stranglerfig/README.md) |
| Microservices | Blue/Green Deployment | [blue_green.py](microservices/bluegreen/blue_green.py) | [README](microservices/bluegreen/README.md) |
| Microservices | Canary Release | [canary_release.py](microservices/canary/canary_release.py) | [README](microservices/canary/README.md) |
| Microservices | Feature Flags | [feature_flags.py](microservices/featureflags/feature_flags.py) | [README](microservices/featureflags/README.md) |
| Microservices | Distributed Tracing | [tracing.py](microservices/distributedtracing/tracing.py) | [README](microservices/distributedtracing/README.md) |
| Microservices | Log Aggregation | [log_aggregation.py](microservices/logaggregation/log_aggregation.py) | [README](microservices/logaggregation/README.md) |
| Microservices | Correlation ID | [correlation_id.py](microservices/correlationid/correlation_id.py) | [README](microservices/correlationid/README.md) |

## Integration tests

| File | Patterns combined |
|---|---|
| `test_gateway_resilience.py` | API gateway -> retry -> circuit breaker -> flaky backend (502, then 503 while open, then recovery) |
| `test_saga_with_facade.py` | Saga steps calling the facade's inventory, payment and shipping subsystems |
| `test_outbox_eventbus_consumer.py` | Outbox relay -> observer EventBus -> idempotent consumer (re-runs, failed publish, crash before mark-sent) |
| `test_command_drives_state.py` | Command history with undo/redo driving the order state machine |
| `test_coffee_shop_flow.py` | Decorator + strategy + factory method + builder in one order flow |
| `test_gateway_http.py` | API gateway over real HTTP on localhost (`http.server` + `urllib`) |
| `test_themed_file_browser.py` | Composite tree rendered through Abstract Factory widgets; an observer EventBus event switches the theme |
| `test_remote_events.py` | Bridge remotes publish device status on the observer EventBus |
| `test_forest_map.py` | Flyweight forests sharing one TreeFactory, exported as a Composite file tree |
| `test_chain_with_iterator.py` | Approval chain walked with `ForwardIterator` / `FilterIterator`; the filter picks the same approver |
| `test_chat_with_memento.py` | Chat drafts edited in the memento `Editor`, undo through `History`, rejected sends restore the draft |
| `test_memento_with_command.py` | `CommandHistory` driving snapshot-based commands on the memento `Editor` |
| `test_cart_report_export.py` | Visitor tax and shipping per item exported as CSV and Markdown by the template-method exporters |
| `test_expression_rules.py` | Interpreter rules as a strategy-lesson pricing strategy, and per-kind shipping rules in a new visitor |
| `test_resilience_request_path.py` | Rate limiter -> bulkhead -> timeout (deadline) -> fallback; saturated bulkhead makes readiness DEGRADED |
| `test_fallback_circuit_breaker.py` | Fallback over retry -> circuit breaker; the open breaker is a DEGRADED health component |
| `test_order_flow_data_patterns.py` | Database per service -> event sourcing -> dead letter queue -> idempotent consumer -> CQRS view (duplicate and poison message, redrive) |
| `test_outbox_to_dead_letter_queue.py` | Outbox relay -> work queue with DLQ -> idempotent consumer (crash before mark-sent, blocked customer) |
| `test_bff_discovery_composition.py` | Gateway -> mobile BFF -> service discovery -> API composition, `order.viewed` through pub/sub; one request over real HTTP on localhost |
| `test_release_pipeline.py` | Strangler fig -> sidecar -> feature flag -> canary (automatic rollback, then 1..100 %) -> blue/green cut-over and rollback |
| `test_strangler_gateway_breaker.py` | API gateway -> strangler router -> circuit breaker (502, 503 while open, rollback to legacy, re-migrate) |
| `test_observability_stack.py` | Correlation id + distributed tracing + log aggregation across gateway -> orders -> payments |
| `test_saga_observability.py` | Saga steps and compensations traced and logged with one correlation id |

## Regression tests

- `test_fixture_<name>.py`: one file per shared fixture, 42 in all (decorator,
  strategy, observer, command, state, circuitbreaker, retry, saga, apigateway,
  abstractfactory, bridge, composite, flyweight, chainofresponsibility,
  iterator, mediator, memento, templatemethod, visitor, interpreter, bulkhead,
  ratelimiter, timeout, fallback, healthcheck, databaseperservice, cqrs,
  eventsourcing, idempotentconsumer, deadletterqueue, servicediscovery,
  apicomposition, backendforfrontend, pubsub, sidecar, stranglerfig, bluegreen,
  canary, featureflags, distributedtracing, logaggregation, correlationid). The
  abstractfactory, bridge, composite and flyweight files also hold those
  patterns' named bug tests, for example
  `test_channel_down_from_the_first_channel_wraps_instead_of_reaching_zero`.
- `test_bug_regressions.py`: named tests for bugs that are easy to reintroduce,
  for example `test_gateway_prefix_must_not_match_inside_a_path_segment` and
  `test_circuit_half_open_failure_restarts_the_reset_timeout`.
- Named bug tests for the newer groups: `test_bug_regressions_gof2.py`,
  `test_bug_regressions_gof3.py`, `test_resilience_bug_regressions.py`,
  `test_microservices_data_bugs.py` (for example
  `test_recording_the_id_before_the_effect_loses_the_effect_when_it_fails`),
  `test_bug_regressions_communication.py` (for example
  `test_heartbeat_does_not_revive_an_expired_instance`),
  `test_bug_regressions_deployment.py` and
  `test_observability_bug_regressions.py`.
