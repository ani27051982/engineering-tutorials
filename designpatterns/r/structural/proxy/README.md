# Proxy (R)

**What it is.** An object with the same interface as a real service that controls access
to it. `CachingProxy` answers repeated reads from memory; `AccessControlProxy` checks the
caller's role first. Both implement `DataService$fetch(key)`, so they are drop-in
replacements for the slow `SlowDataService`.

**When to use it.** Lazy loading, caching, access control, rate limiting, logging or
remote access, added without changing the real service or its callers.

## Trade-offs

| Pros | Cons |
|---|---|
| Callers do not change | Cached data can be stale (TTL and `invalidate()` limit this) |
| Backend load drops (tests prove it with `calls`) | Memory use grows with the cache |
| Cross-cutting concerns stay out of the service | Another layer to reason about when debugging |

Errors are **not** cached: a failed lookup is retried next time, so a transient fault
does not become permanent. Time is an injected clock, so TTL tests never sleep.

## API

| Name | Purpose |
|---|---|
| `SlowDataService$new(data, delay_ms, sleep)`: `fetch()`, `put()`, field `calls` | Real subject; missing key → `key_not_found_error` |
| `CachingProxy$new(service, ttl_ms = Inf, clock)`: `fetch()`, `invalidate(key = NULL)`, fields `hits`, `misses` | Caching proxy |
| `AccessControlProxy$new(service, role, allowed_roles)`: `fetch()` | Protection proxy; denied → `access_denied_error` |

## Usage

```r
svc <- SlowDataService$new(list(a = "alpha"))
proxy <- CachingProxy$new(svc)
proxy$fetch("a"); proxy$fetch("a")
svc$calls   # 1
```

## Common mistakes

* Caching errors, or caching forever with no invalidation path.
* A proxy whose interface drifts from the real subject, so it is no longer a drop-in.
* Sharing one cache environment between instances by making it an R6 field default.

## How to run

`proxy.R` ends with a demo that exercises this lesson and prints each step; it sits in
an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript structural/proxy/proxy.R
```
