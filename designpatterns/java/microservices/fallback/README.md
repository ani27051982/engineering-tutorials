# Fallback (graceful degradation) (Java)

**What it is.** When a dependency fails, answer with something worse but
still useful instead of an error. A recommendations service tries the
recommendation engine (primary); if that fails it serves the user's **last
known good** recommendations; if it has none, a **static default** (the
bestsellers list). Every answer says where it came from, so callers and
dashboards can see when the service is degraded.

Code: FallbackChain.java, FallbackResult.java, FallbackSource.java, NoFallbackLeftException.java.

## How to run

`FallbackChain.java` has a `main` that runs this lesson on a small example and prints one line per step: a recommendations call answers from the primary service while it works (and remembers the answer), from that last known good value when the primary fails, from a static default for a key never seen before, and fails with `NoFallbackLeftException` when no default is configured.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.fallback.FallbackChain
# or without make:
mvn -q compile && java -cp target/classes microservices.fallback.FallbackChain
```

## How it works

```text
primary(key)       ok    -> store in the cache under key, return (value, "primary")
                   fails -> cache has key?      yes -> (cached value, "cache")
                                                no  -> default supplier?  ok -> (default, "default")
                                                                          fails / none -> no-fallback-left error
```

1. Every primary success replaces the cached value for that key.
2. A cache miss counts as a failed fallback and the chain moves on.
3. A failing default supplier is one more failed fallback; the default is
   **not** cached (it would come back labelled `cache`, as if it were the user's
   last good value).
4. When nothing is left, the chain fails with an error that lists the
   failure of every step tried. Failures never touch the cache, and the
   cache is per key.

Behaviour matches `fixtures/regression/fallback.json`.

## When to use it

* Read paths where a stale or generic answer is better than none:
  recommendations, product pages, prices shown for browsing, feature flags.
* Behind a circuit breaker, bulkhead or timeout: they decide *when* to stop
  calling the dependency; the fallback decides *what to answer instead*.

## Trade-offs

* **Pro:** users keep a working page during an outage; failures become a
  quality drop instead of an error rate.
* **Con:** stale data can be wrong. Never fall back silently on anything
  that must be exact (a balance, stock you are about to sell, a payment
  result). Expose the source so the UI can say "showing saved results".
* The cache costs memory and is per instance; a real service bounds it
  (LRU, TTL) or uses a shared cache.
* A fallback hides failures: alert on the rate of `cache` and `default`
  answers, not only on errors.

## Public API

| Member | Meaning |
|---|---|
| `new FallbackChain<>(Function<String, V> primary)` / `(primary, Supplier<V> defaultSupplier)` | no default / with a default |
| `FallbackResult<V> get(key)` | record `(value, source)`; source is `PRIMARY`, `CACHE` or `DEFAULT` (`value()` gives `"primary"`...) |
| `Optional<V> cached(key)` | the last known good value |
| `NoFallbackLeftException` | `key()`, `failures()` (step → reason, in chain order), `httpStatus()` |

## Usage

```java
FallbackChain<List<String>> recommendations =
        new FallbackChain<>(engine::recommend, () -> List.of("bestsellers"));
FallbackResult<List<String>> r = recommendations.get("user-42");
response.header("X-Recommendations-Source", r.source().value());   // primary / cache / default
```

## Common mistakes

* Caching the default as if it were a real answer.
* Caching failures or partial results.
* A fallback that calls the same failing dependency again.
* A fallback that is itself slow or fragile (a second remote call with no
  timeout).
* Returning the fallback value without its source, so nobody notices the
  service is degraded.
