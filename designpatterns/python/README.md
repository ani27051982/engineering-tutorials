# Design patterns in Python

Seventeen patterns, each in its own folder with commented code, a README and
tests: the classic creational, structural and behavioral patterns, plus five
microservice patterns implemented in-process so every behaviour is
deterministic (time and sleeping are always injected).

The same folders exist in every language of this repo (`../java`, `../go`, ...),
and all of them pass the shared golden cases in `../fixtures/regression/`.

## Layout

```text
designpatterns/python/
├── creational/
│   ├── singleton/        app_config.py        AppConfig (lazy, thread-safe)
│   ├── factorymethod/    notification_factory.py
│   ├── builder/          http_request.py      HttpRequestBuilder -> HttpRequest
│   └── prototype/        document.py          Document.clone, PrototypeRegistry
├── structural/
│   ├── adapter/          temperature.py       Fahrenheit sensor -> Celsius interface
│   ├── decorator/        coffee.py            Beverage + Milk/Sugar/Whip
│   ├── facade/           order_facade.py      OrderFacade over inventory/payment/shipping
│   └── proxy/            data_service.py      CachingProxy, AccessControlProxy
├── behavioral/
│   ├── strategy/         pricing.py           regular / percentage / bulk pricing
│   ├── observer/         event_bus.py         EventBus (topic pub/sub)
│   ├── command/          editor.py            undo/redo text editor
│   └── state/            order_state.py       order lifecycle, one class per state
├── microservices/
│   ├── apigateway/       gateway.py, http_server.py
│   ├── circuitbreaker/   circuit_breaker.py
│   ├── retry/            retry_policy.py
│   ├── saga/             saga.py
│   └── outbox/           outbox.py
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
- **Injected time.** Circuit breaker, caching proxy and retry take a `clock` or
  `sleeper` callable; tests pass `tests.helpers.FakeClock` or `list.append`.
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
| Creational | Builder | [http_request.py](creational/builder/http_request.py) | [README](creational/builder/README.md) |
| Creational | Prototype | [document.py](creational/prototype/document.py) | [README](creational/prototype/README.md) |
| Structural | Adapter | [temperature.py](structural/adapter/temperature.py) | [README](structural/adapter/README.md) |
| Structural | Decorator | [coffee.py](structural/decorator/coffee.py) | [README](structural/decorator/README.md) |
| Structural | Facade | [order_facade.py](structural/facade/order_facade.py) | [README](structural/facade/README.md) |
| Structural | Proxy | [data_service.py](structural/proxy/data_service.py) | [README](structural/proxy/README.md) |
| Behavioral | Strategy | [pricing.py](behavioral/strategy/pricing.py) | [README](behavioral/strategy/README.md) |
| Behavioral | Observer | [event_bus.py](behavioral/observer/event_bus.py) | [README](behavioral/observer/README.md) |
| Behavioral | Command | [editor.py](behavioral/command/editor.py) | [README](behavioral/command/README.md) |
| Behavioral | State | [order_state.py](behavioral/state/order_state.py) | [README](behavioral/state/README.md) |
| Microservices | API Gateway | [gateway.py](microservices/apigateway/gateway.py) | [README](microservices/apigateway/README.md) |
| Microservices | Circuit Breaker | [circuit_breaker.py](microservices/circuitbreaker/circuit_breaker.py) | [README](microservices/circuitbreaker/README.md) |
| Microservices | Retry | [retry_policy.py](microservices/retry/retry_policy.py) | [README](microservices/retry/README.md) |
| Microservices | Saga | [saga.py](microservices/saga/saga.py) | [README](microservices/saga/README.md) |
| Microservices | Transactional Outbox | [outbox.py](microservices/outbox/outbox.py) | [README](microservices/outbox/README.md) |

## Integration tests

| File | Patterns combined |
|---|---|
| `test_gateway_resilience.py` | API gateway -> retry -> circuit breaker -> flaky backend (502, then 503 while open, then recovery) |
| `test_saga_with_facade.py` | Saga steps calling the facade's inventory, payment and shipping subsystems |
| `test_outbox_eventbus_consumer.py` | Outbox relay -> observer EventBus -> idempotent consumer (re-runs, failed publish, crash before mark-sent) |
| `test_command_drives_state.py` | Command history with undo/redo driving the order state machine |
| `test_coffee_shop_flow.py` | Decorator + strategy + factory method + builder in one order flow |
| `test_gateway_http.py` | API gateway over real HTTP on localhost (`http.server` + `urllib`) |

## Regression tests

- `test_fixture_<name>.py`: one file per shared fixture (decorator, strategy,
  observer, command, state, circuitbreaker, retry, saga, apigateway).
- `test_bug_regressions.py`: named tests for bugs that are easy to reintroduce,
  for example `test_gateway_prefix_must_not_match_inside_a_path_segment` and
  `test_circuit_half_open_failure_restarts_the_reset_timeout`.
