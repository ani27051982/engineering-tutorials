# Proxy (Node.js)

**What it is.** An object with the same interface as a real service that
controls access to it. Here, in front of `SlowDataService.fetch(key)`:

- `CachingProxy`: answers repeated reads from memory with a TTL (injected
  clock) and coalesces concurrent requests for the same key;
- `AccessControlProxy`: refuses callers without the required role before the
  backend is touched.

**When to use it.** Caching, access control, lazy loading, logging or rate
limiting without changing the real service or its callers.

## Trade-offs

- **Pro:** transparent to callers; concerns stay separate and stackable
  (`new AccessControlProxy(new CachingProxy(...), user, policy)`; the access
  check goes outside, because a shared cache in front of it would hand one
  user's answer to the next).
- **Con (caching):** stale reads until the TTL expires or `invalidate()` is
  called; memory grows with the number of keys.
- **Con:** a proxy hides latency differences, which can surprise callers.

**Node.js notes.** The cache stores *promises*, not values. A request that
arrives while the first fetch is in flight gets the same promise, so N
concurrent readers cause one backend call. A rejected promise is evicted, so
an outage is never cached. `SlowDataService.calls`, `proxy.hits` and
`proxy.misses` let tests prove cache hits.

## API

| Member | Description |
|---|---|
| `new SlowDataService(data, { failKeys })` | `fetch(key)` (→ `NotFoundError`), `put`, `calls` |
| `new CachingProxy(service, { ttlMs, now })` | `fetch`, `invalidate`, `size`, `hits`, `misses` |
| `new AccessControlProxy(service, { name, roles }, policy)` | `fetch` (→ `AccessDeniedError`) |

## Usage

```js
const backend = new SlowDataService({ 'user:1': 'Ada' });
const proxy = new CachingProxy(backend, { ttlMs: 1000 });
await proxy.fetch('user:1');
await proxy.fetch('user:1');
backend.calls; // 1
```

## Common mistakes

- Caching the *value* after `await`, so concurrent misses all hit the backend.
- Caching rejected promises (guarded by a named regression test).
- Using `Date.now()` directly, which makes TTL tests slow or flaky.

## How to run

`data-proxy.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node structural/proxy/data-proxy.js
```
