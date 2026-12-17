# Singleton

**One instance per process, reachable from anywhere.** `AppConfig.instance()`
creates the configuration object the first time it is asked for (lazy) and
returns that same object forever after.

## When to use

- Something must exist exactly once per process: a configuration snapshot, a
  connection pool, a metrics registry.
- Creating it is costly, so you want it built on first use, not at import time.

Prefer plain dependency injection (pass a `config` argument) whenever you can.
In Python a module-level object (`config = AppConfig(...)` in `settings.py`) is
already a de-facto singleton and is often all you need.

## Trade-offs

| Pro | Con |
|---|---|
| One shared object, no wiring | Hidden dependency: callers do not show it in their signature |
| Lazy creation | Global mutable state leaks between tests |
| Thread-safe creation (double-checked locking) | Hard to replace with a fake for one caller only |

**Why singletons hurt testability:** test A sets `feature_x = True`, test B
assumes the default, and B now passes or fails depending on test order. That
is why this tutorial ships `reset_for_tests()` and the unit tests call it in an
autouse fixture.

## API

| Member | Meaning |
|---|---|
| `AppConfig.instance()` | The shared instance (created on first call, thread-safe) |
| `get(key, default=None)` / `set(key, value)` | Read / write a setting (`set` rejects empty keys) |
| `as_dict()` | Copy of all settings |
| `AppConfig.reset_for_tests()` | **Test only**: forget the instance |
| `AppConfig.constructions` | How many times the constructor ran (for tests) |
| `AppConfig()` | Raises `TypeError`: use `instance()` |

## Usage

```python
from creational.singleton import AppConfig

AppConfig.instance().set("log_level", "DEBUG")
assert AppConfig.instance().get("log_level") == "DEBUG"
assert AppConfig.instance() is AppConfig.instance()
```

## Common mistakes

- Checking `if _instance is None` without a lock: two threads can both see
  `None` and build two "singletons". The unit test starts 32 threads behind a
  barrier to provoke exactly that race.
- Creating the instance at import time: every importer pays the cost, even
  tests that never use it.
- Using a singleton to avoid passing arguments: you trade a visible parameter
  for an invisible global.
- Forgetting to reset it between tests.

## How to run

The `main()` at the end of [app_config.py](app_config.py) is a runnable demo
(one shared `AppConfig`, created lazily, and the guard against `AppConfig()`);
run it from the language folder:

```bash
cd designpatterns/python
python3 -m creational.singleton.app_config
```
