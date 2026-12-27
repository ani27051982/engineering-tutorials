# Proxy

Package `structural.proxy` · tests: `tests/unit/structural/proxy/`, plus the integration and regression suites.

## How to run

`CachingProxy.java` has a `main` that runs this lesson on a small example and prints one line per step: a caching proxy answers repeated reads without calling the slow service until its TTL runs out (on a fake clock, so nothing sleeps), and an access-control proxy stacked in front refuses a guest before the call goes any further.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=structural.proxy.CachingProxy
# or without make:
mvn -q compile && java -cp target/classes structural.proxy.CachingProxy
```

## Concept
A stand-in with the same interface as the real object that controls access to it. `CachingProxy` answers repeated `fetch` calls from memory (with a TTL on an injected clock); `AccessControlProxy` checks the caller's role first. `SlowDataService` counts backend calls so tests can prove cache hits. `CachingProxy` is not thread-safe: it keeps its entries in a plain `HashMap`.

## When to use it
- Caching expensive or remote calls.
- Access control, rate limiting, lazy loading, logging, remote stubs.

## Trade-offs
| Pro | Con |
|---|---|
| Transparent to callers (same interface) | Cache: stale reads until expiry or invalidation |
| Proxies stack (auth in front of cache in front of service) | Hidden cost: callers cannot tell a hit from a miss |
| Easy to test with an injected clock | Unbounded caches grow forever (this one has no size limit, a real one should) |

Errors are not cached: a missing key may appear later, and caching failures would hide recoveries. An entry is fresh while `now - storedAt < ttl`.

## API
| Member | Meaning |
|---|---|
| `DataService.fetch(key)` | the shared interface; unknown key: `NoSuchElementException` |
| `SlowDataService(records)` | real subject; `backendCalls()`, `update(key, value)` |
| `CachingProxy(target, ttlMillis, clock)` | `hits()`, `misses()`, `invalidate(key)` |
| `AccessControlProxy(target, role, allowedRoles)` | denied: `AccessDeniedException`, target never called |

## Usage
```java
DataService users = new AccessControlProxy(
        new CachingProxy(new SlowDataService(db), 60_000, System::currentTimeMillis),
        currentUser.role(), Set.of("admin", "staff"));
users.fetch("u1");
```

## Common mistakes
- Checking access after the cache, so a denied caller can still read cached data or warm the cache.
- Using `System.currentTimeMillis()` directly: tests then have to sleep.
- Caching exceptions or `null`.
