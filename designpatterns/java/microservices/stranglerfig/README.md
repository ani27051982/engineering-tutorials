# Strangler Fig

**Replace a legacy system one route at a time, with a router in front of both.**
Like the fig that grows around a tree until the tree is gone, a new service
takes over a legacy system piece by piece. A `StranglerRouter` sends every
migrated path prefix to the modern service and everything else to legacy.
Routes are migrated one at a time and can be rolled back at once. In shadow
mode legacy still answers, while `GET`s are also sent to the modern service
and any difference is recorded, so new code is tested on real traffic before
anyone depends on it.

## How to run

`StranglerRouter.java` has a `main` that runs this lesson on a small example and prints one line per step: requests go to the legacy monolith until a route prefix is moved. In shadow mode legacy still answers while the new service is called too and differences are recorded; after `migrate` the new service answers; `rollback` puts legacy back in one call. Invalid prefixes and double migrations are rejected.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.stranglerfig.StranglerRouter
# or without make:
mvn -q compile && java -cp target/classes microservices.stranglerfig.StranglerRouter
```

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
  when status or body differ (or it crashed). The user always gets legacy's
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

Package `microservices.stranglerfig`.

| Type / member | Meaning |
|---|---|
| `StranglerRouter(ServiceHandler legacy, ServiceHandler modern)` | Everything starts on legacy; is itself a `ServiceHandler` |
| `shadow(prefix)`, `migrate(prefix)`, `rollback(prefix)` | Change one route; throw `StranglerException` (an `IllegalArgumentException`) |
| `String route(String path)` | `StranglerRouter.LEGACY` or `StranglerRouter.MODERN` |
| `GatewayResponse handle(GatewayRequest)` | Serve; shadow-compare GETs |
| `List<String> mismatches()` | Shadow differences, oldest first |
| `List<String> routes()` | `"<prefix>=<mode>"`, sorted; `enum RouteMode { SHADOW, MIGRATED }` |

## Usage

```java
StranglerRouter router = new StranglerRouter(
        r -> GatewayResponse.of(200, "ok:" + r.path()),           // legacy monolith
        r -> GatewayResponse.of(200, "ok:" + r.path() + ":v2"));  // new service
router.shadow("/orders");
router.handle(GatewayRequest.get("/orders/1"));     // answered by legacy, compared with modern
// router.mismatches() == ["GET /orders/1 legacy=200:ok:/orders/1 modern=200:ok:/orders/1:v2"]

router.migrate("/orders");
// router.route("/orders/1") == "modern", router.route("/users/1") == "legacy"
router.rollback("/orders");                         // one call puts legacy back
```

## Common mistakes

- Shadowing writes: a shadowed `POST` executes the order twice. Only `GET`
  is shadowed here.
- Prefix matching with a bare `startswith`, so `/orders` also captures
  `/ordersx`.
- Letting an exception from the shadow call reach the user of a route that
  legacy serves perfectly well.
- Migrating without a rollback path, or rolling back by redeploying instead
  of flipping the route.
- Never finishing: the legacy system is only gone when `/` is migrated and
  legacy is switched off.
