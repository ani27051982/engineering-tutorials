# Singleton

Package `creational.singleton` · tests: `tests/unit/creational/singleton/`, plus the integration and regression suites.

## How to run

`AppConfig.java` has a `main` that runs this lesson on a small example and prints one line per step: two look-ups return the same `AppConfig`, a setting written through one reference is visible through the other, the constructor ran exactly once, and a blank key is rejected.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=creational.singleton.AppConfig
# or without make:
mvn -q compile && java -cp target/classes creational.singleton.AppConfig
```

## Concept
Guarantees that a class has exactly one instance and gives the whole process one access point to it. Here `AppConfig` holds application settings.

## When to use it
- A resource that really is process-wide: configuration loaded once, a connection pool, a metrics registry.
- Avoid it for anything you would like to replace in a test. Creating one object at start-up and passing it in (dependency injection) gives the same "only one" without the global access.

## Trade-offs
| Pro | Con |
|---|---|
| One shared instance, created lazily | Global state: tests leak values into each other unless they reset it |
| Thread-safe creation with double-checked locking | Callers cannot be handed a fake; hidden dependency |
| Cheap reads after the first call (one `volatile` read) | Needs `volatile` + a second check; easy to get subtly wrong |

**Why singletons hurt testability:** every caller reaches the object through `AppConfig.getInstance()`, so a test cannot substitute a fake, and state written by one test survives into the next. That is why this lesson needs `resetForTesting()` and calls it in `@BeforeEach`.

The simplest thread-safe lazy singleton in Java is the holder idiom (`private static class Holder { static final AppConfig INSTANCE = new AppConfig(); }`) or a one-element `enum`; the class loader guarantees thread safety. Neither can be reset, which is why this lesson uses double-checked locking.

## API
| Member | Meaning |
|---|---|
| `static AppConfig getInstance()` | the one instance, created on first use |
| `static void resetForTesting()` | test-only: forget the instance |
| `static int creationCount()` | how many times the constructor ran (tests prove it is 1) |
| `Optional<String> get(key)`, `getOrDefault(key, fallback)` | read a setting |
| `void set(key, value)` | write a setting (blank key or null value: `IllegalArgumentException`) |

## Usage
```java
AppConfig config = AppConfig.getInstance();
config.set("feature.dark-mode", "on");
String env = config.getOrDefault("app.env", "dev");
```

## Common mistakes
- Forgetting `volatile` on the instance field: another thread may see a reference to a half-built object.
- Checking `instance == null` only outside the lock: two threads both create an instance.
- Not resetting between tests, then wondering why a test passes alone and fails in the suite.
- Using a singleton to avoid passing a parameter. That is a global variable with extra steps.
