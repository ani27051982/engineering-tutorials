# Proxy

**A stand-in with the same interface as the real object, controlling access to it.**
`CachingProxy` answers repeated lookups from memory; `AccessControlProxy`
checks the caller's role first. Callers cannot tell either from the real
`SlowDataService`.

## When to use

- Caching proxy: the real call is slow or expensive and results can be reused
  for a while.
- Protection proxy: access rules must be enforced before reaching the object.
- (Other kinds: remote proxy, lazy-loading "virtual" proxy, logging proxy.)

## Trade-offs

- Pro: adds behaviour without changing the real service or its callers.
- Pro: proxies stack (`AccessControlProxy(CachingProxy(service))`).
- Con (cache): stale data for up to `ttl_ms`; memory grows with distinct keys
  (no eviction here, a real cache needs a size bound such as LRU).
- Con: an extra layer to understand when debugging.

Decorator vs proxy: the structure is identical (wrap, same interface). A
decorator *adds features*; a proxy *controls access* to the same feature.

## API

| Member | Meaning |
|---|---|
| `DataService` | Protocol: `fetch(key) -> str` |
| `SlowDataService(data, latency_ms, sleeper)` | Real subject; `calls` counts backend hits |
| `CachingProxy(service, clock, ttl_ms)` | Fresh while `now - stored_at < ttl_ms`; `hits`, `misses`, `invalidate(key)`; errors are not cached |
| `AccessControlProxy(service, role, allowed_roles)` | `PermissionError` before reaching the backend |

## Usage

```python
from structural.proxy import CachingProxy, SlowDataService

now = [0]
service = SlowDataService({"user:1": "Ann"})
proxy = CachingProxy(service, clock=lambda: now[0], ttl_ms=1000)
proxy.fetch("user:1"); proxy.fetch("user:1")
assert service.calls == 1
```

## Common mistakes

- Reading the real clock inside the proxy: tests then need `sleep`. Inject it.
- Caching errors (a missing key stays "missing" after it is created).
- Off-by-one on expiry: decide whether an entry exactly `ttl_ms` old is fresh
  (here: it is stale) and test that boundary.

## How to run

The `main()` at the end of [data_service.py](data_service.py) is a runnable
demo (a caching proxy with a fake clock, and an access-control proxy stacked on
top); run it from the language folder:

```bash
cd designpatterns/python
python3 -m structural.proxy.data_service
```
