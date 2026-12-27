# Strangler Fig

**Replace a legacy system one route at a time, with a router in front of both.**
Like the fig that grows around a tree until the tree is gone, a new service
takes over a legacy system piece by piece. A `StranglerRouter` sends every
migrated path prefix to the modern service and everything else to legacy.
Routes are migrated one at a time and can be rolled back at once. In shadow
mode legacy still answers, while `GET`s are also sent to the modern service
and any difference is recorded, so new code is tested on real traffic before
anyone depends on it.

## How it works

- Each routed prefix has a mode: `shadow` or `migrated`. A prefix must
  start with `/` and must not end with `/` (except `/`, the catch-all that
  ends the migration).
- Matching is the API gateway's: on path-segment boundaries (`/orders`
  covers `/orders` and `/orders/7`, never `/ordersx`), and the **longest**
  matching prefix decides. So `/orders` can be migrated while
  `/orders/export` stays in shadow.
- `migrate` (from nothing or from shadow), `shadow` (only for a new prefix)
  and `rollback` (removes a prefix) fail on invalid or conflicting input.
- `handle`: migrated, the modern service answers. Otherwise legacy answers;
  in shadow mode and for `GET` only, the modern service is called as well and
  a mismatch line `GET /search legacy=200:... modern=500:boom` is recorded
  when status or body differ (or it returned an error). The user always gets legacy's
  answer.

The behaviour is pinned by `designpatterns/fixtures/regression/stranglerfig.json`.

## When to use it

- A large legacy system has to be replaced and a big-bang rewrite is too risky.
- The system is reached over an interface you can intercept (HTTP paths,
  message types), so traffic can be split per feature.
- You want to compare the new implementation with the old one on production
  traffic before switching (shadow mode).

## Trade-offs

- Pro: value is delivered route by route; every step is small and reversible.
- Pro: shadow traffic finds differences that tests did not think of.
- Con: two systems run (and must be kept in sync, especially their data)
  for the whole migration, which can take years.
- Con: the router is a new critical component and a single point of failure.
- Con: every shadowed request is served twice, once by each system. Here the
  second call runs before the user gets the answer, so a slow or hanging new
  service slows the user down. Real routers send the copy in the background,
  with a timeout.

## Public API

Package `tutorials/designpatterns/microservices/stranglerfig`. `*StranglerRouter`
is an `apigateway.Handler` and is safe for concurrent use; handlers are called
without its lock held.

| Member | Meaning |
|---|---|
| `New(legacy, modern) *StranglerRouter` | Two handlers; everything starts on legacy |
| `Shadow(prefix)` / `Migrate(prefix)` / `Rollback(prefix) error` | Change one route; `ErrInvalidPrefix`, `ErrAlreadyRouted`, `ErrNotRouted` |
| `Route(path) string` | `Legacy` (`"legacy"`) or `Modern` (`"modern"`) |
| `Handle(req) (Response, error)` | Serve; shadow-compare GETs; legacy's own error is returned unchanged |
| `Mismatches() []string` | Shadow differences, oldest first (a copy) |
| `Routes() []string` | `"<prefix>=<mode>"`, sorted by prefix; modes are `Shadow` / `Migrated` (`RouteMode`) |

## Usage

```go
reply := func(suffix string) apigateway.Handler {
	return apigateway.HandlerFunc(func(r apigateway.Request) (apigateway.Response, error) {
		return apigateway.Response{Status: 200, Body: "ok:" + r.Path + suffix}, nil
	})
}
router := stranglerfig.New(reply(""), reply(":v2")) // legacy monolith, new service
router.Shadow("/orders")
router.Handle(apigateway.Request{Method: "GET", Path: "/orders/1"}) // legacy answers, modern is compared
// router.Mismatches() == []string{"GET /orders/1 legacy=200:ok:/orders/1 modern=200:ok:/orders/1:v2"}

router.Migrate("/orders")
// router.Route("/orders/1") == "modern", router.Route("/users/1") == "legacy"
router.Rollback("/orders") // one call puts legacy back
```

## Common mistakes

- Shadowing writes: a shadowed `POST` executes the order twice. Only `GET`
  is shadowed here.
- Prefix matching with a bare `strings.HasPrefix`, so `/orders` also captures
  `/ordersx`.
- Returning the shadow call's error to the user of a route that
  legacy serves perfectly well.
- Migrating without a rollback path, or rolling back by redeploying instead
  of flipping the route.
- Never finishing: the legacy system is only gone when `/` is migrated and
  legacy is switched off.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/stranglerfig/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
