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
  when status or body differ. The user always gets legacy's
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

Module `designpatterns::microservices::stranglerfig`.

| Item | Meaning |
|---|---|
| `StranglerRouter::new(legacy, modern)` | Two closures; everything starts on legacy |
| `shadow(prefix)` / `migrate(prefix)` / `rollback(prefix)` | Change one route; `Err(StranglerError::InvalidPrefix / AlreadyRouted / NotRouted)` |
| `route(path) -> &'static str` | `LEGACY` (`"legacy"`) or `MODERN` (`"modern"`) |
| `handle(&mut self, &Request) -> Response` | Serve; shadow-compare GETs |
| `mismatches() -> &[String]` | Shadow differences, oldest first |
| `routes() -> Vec<String>` | `"<prefix>=<mode>"`, sorted by prefix; modes are `RouteMode::Shadow` / `Migrated` |

## Usage

```rust
use designpatterns::microservices::apigateway::{Request, Response};
use designpatterns::microservices::stranglerfig::{StranglerRouter, MODERN};

let mut router = StranglerRouter::new(
    |r: &Request| Response::new(200, &format!("ok:{}", r.path)),    // legacy monolith
    |r: &Request| Response::new(200, &format!("ok:{}:v2", r.path)), // new service
);
router.shadow("/search").unwrap();
assert_eq!(router.handle(&Request::new("GET", "/search")).body, "ok:/search"); // legacy answers
assert_eq!(router.mismatches(), ["GET /search legacy=200:ok:/search modern=200:ok:/search:v2"]);

router.migrate("/orders").unwrap();
assert_eq!(router.route("/orders/7"), MODERN);
router.rollback("/orders").unwrap(); // back to legacy at once
assert_eq!(router.routes(), ["/search=shadow"]);
```

## Common mistakes

- Shadowing writes: a shadowed `POST` executes the order twice. Only `GET`
  is shadowed here.
- Prefix matching with a bare `starts_with`, so `/orders` also captures
  `/ordersx`.
- Letting a failing shadow call change the answer of the user of a route that
  legacy serves perfectly well.
- Migrating without a rollback path, or rolling back by redeploying instead
  of flipping the route.
- Never finishing: the legacy system is only gone when `/` is migrated and
  legacy is switched off.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example microservices_stranglerfig
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
