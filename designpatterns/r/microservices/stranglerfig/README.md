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
  when status or body differ (or it called `stop()`). The user always gets legacy's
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

File `stranglerfig.R`. Prefix matching is `prefix_matches()` from
`apigateway.R`, so the router and the gateway always agree.

| Name | Meaning |
|---|---|
| `StranglerRouter$new(legacy, modern)` | Two handler functions; everything starts on legacy |
| `$shadow(prefix)` / `$migrate(prefix)` / `$rollback(prefix)` | Change one route; invalid or conflicting steps signal class `strangler_error` |
| `$route(path)` | `LEGACY` (`"legacy"`) or `MODERN` (`"modern"`) |
| `$handle(request)` | Serve; shadow-compare GETs (a missing `method` means `GET`) |
| `$mismatches()` | Character vector of shadow differences, oldest first |
| `$routes()` | `"<prefix>=<mode>"`, sorted by prefix in byte order; modes are `RouteMode$SHADOW` / `RouteMode$MIGRATED` |

## Usage

```r
source("load_all.R")
router <- StranglerRouter$new(
  function(request) http_response(200L, paste0("ok:", request$path)),       # legacy monolith
  function(request) http_response(200L, paste0("ok:", request$path, ":v2")) # new service
)
router$shadow("/search")
router$handle(list(method = "GET", path = "/search"))$body # "ok:/search" (legacy answers)
router$mismatches() # "GET /search legacy=200:ok:/search modern=200:ok:/search:v2"

router$migrate("/orders")
router$route("/orders/7") # "modern"
router$rollback("/orders") # back to legacy at once
router$routes()            # "/search=shadow"
```

## Common mistakes

- Shadowing writes: a shadowed `POST` executes the order twice. Only `GET`
  is shadowed here.
- Prefix matching with a bare `startsWith`, so `/orders` also captures
  `/ordersx`.
- Letting an error from the shadow call reach the user of a route that
  legacy serves perfectly well.
- Migrating without a rollback path, or rolling back by redeploying instead
  of flipping the route.
- Never finishing: the legacy system is only gone when `/` is migrated and
  legacy is switched off.

## How to run

`stranglerfig.R` ends with a demo that exercises this lesson and prints each step; it
sits in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as
a script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/stranglerfig/stranglerfig.R
```
