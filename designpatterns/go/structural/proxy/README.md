# Proxy (Go)

**What it is.** An object with the same interface as a real service that
stands in front of it and controls access. `CachingProxy` remembers answers
from a slow backend for a TTL; `ProtectionProxy` checks the caller's role.

**When to use it.** Caching, access control, lazy initialisation, rate
limiting, logging: anything that should happen around calls without the
caller or the service knowing.

## Trade-offs

* Pro: transparent to callers (`DataService` in, `DataService` out), so
  proxies stack: `NewProtectionProxy(NewCachingProxy(backend, ...), role)`.
* Con (caching): stale data for up to one TTL; `Invalidate` helps when you know
  a value changed.
* Con: no request coalescing, so two simultaneous misses both hit the backend
  (`golang.org/x/sync/singleflight` solves that).
* Errors are not cached on purpose: a transient failure should not stick.

## API

```go
type DataService interface { Fetch(key string) (string, error) }
func NewSlowDataService(data map[string]string, latency time.Duration, sleep func(time.Duration)) *SlowDataService
func NewCachingProxy(backend DataService, ttl time.Duration, now func() time.Time) *CachingProxy
func (p *CachingProxy) Invalidate(key string)
func (p *CachingProxy) Stats() (hits, misses int)
func NewProtectionProxy(backend DataService, role string) *ProtectionProxy // "admin/" keys need role admin
var ErrNotFound, ErrForbidden error
```

Time and sleep are injected; `SlowDataService.Calls()` lets tests prove a
cache hit never reached the backend.

## Usage

```go
backend := proxy.NewSlowDataService(data, 200*time.Millisecond, time.Sleep)
svc := proxy.NewCachingProxy(backend, time.Minute, time.Now)
v, err := svc.Fetch("user/1") // slow
v, err = svc.Fetch("user/1")  // instant
```

## Common mistakes

* Holding the cache lock while calling the backend (one slow key blocks all).
* Calling `time.Now()` directly, which makes TTL tests sleep.
* Checking expiry with `<=` versus `<` inconsistently; here an entry is fresh
  while `now < expires`.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./structural/proxy/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
