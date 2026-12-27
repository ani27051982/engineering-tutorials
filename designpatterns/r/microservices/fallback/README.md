# Fallback (graceful degradation) (R)

**What it is.** When a dependency fails, answer with something worse but
still useful instead of an error. A recommendations service tries the
recommendation engine (primary); if that fails it serves the user's **last
known good** recommendations; if it has none, a **static default** (the
bestsellers list). Every answer says where it came from, so callers and
dashboards can see when the service is degraded.

Code: fallback.R.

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
| `FallbackChain$new(primary, default_supplier = NULL)` | `primary(key)` and `default_supplier()` may `stop()` |
| `$get(key)` | `list(value, source)` with source `"primary"`, `"cache"` or `"default"` |
| `$cached(key)` | last known good value or `NULL` |
| condition class `no_fallback_left_error` | fields `key`, `failures` (named: step → reason) |

## Usage

```r
chain <- FallbackChain$new(function(user) stop("engine down"), function() "bestsellers")
chain$get("user-42")
#> list(value = "bestsellers", source = "default")
tryCatch(FallbackChain$new(function(user) stop("down"))$get("u1"),
         no_fallback_left_error = function(e) e$failures)
#> primary: "down", cache: "no cached value", default: "no default configured"
```

## Common mistakes

* Caching the default as if it were a real answer.
* Caching failures or partial results.
* A fallback that calls the same failing dependency again.
* A fallback that is itself slow or fragile (a second remote call with no
  timeout).
* Returning the fallback value without its source, so nobody notices the
  service is degraded.

## How to run

`fallback.R` ends with a demo that exercises this lesson and prints each step; it sits
in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/fallback/fallback.R
```
