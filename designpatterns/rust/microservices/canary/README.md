# Canary Release

**Send a growing share of users to the new version, watch its errors, and roll back automatically.**
Like the canary that warned miners, a small group of users meets the new
version first. A `CanaryRelease` routes each user by a stable bucket of their
id, promotes the canary through 1, 5, 25, 50 and 100 percent, keeps metrics
per version and rolls back to 0 percent by itself when the canary's error rate
in the current stage exceeds a threshold.

## How it works

- **Stable bucket.** `stable_bucket(user_id) = fnv1a32(user_id) mod 100`,
  FNV-1a 32-bit over the UTF-8 bytes (offset basis 2166136261, prime
  16777619, arithmetic mod 2^32). The same id gives the same bucket in every
  process and every language; a language's built-in string hash would not.
- **Routing.** A user is on the canary when their bucket is below the current
  percentage. Their version never flips between requests, and the canary
  group only grows from stage to stage.
- **Stages.** `promote` moves PENDING (0 %) to RUNNING at 1, 5, 25, 50 and to
  COMPLETE at 100, and resets the stage metrics each time.
- **Automatic rollback.** Every canary outcome is recorded. While RUNNING,
  once the stage has at least `min_requests` canary requests and
  `stage_errors * 1000 > threshold_per_mille * stage_requests` (integers, no
  division, strictly greater), the release goes to ROLLED_BACK at 0 %. Stable
  errors never count against the canary; at COMPLETE the canary has replaced
  stable and is no longer judged.
- `serve(user_id, request)` routes, calls the version, records
  `status < 500` as success and returns the answer.

The behaviour and known hash values are pinned by
`designpatterns/fixtures/regression/canary.json`.

## When to use it

- A release is risky and real traffic is the only convincing test.
- You can measure success per version (error rate, latency) automatically.
- Users must have a consistent experience: the same user sees the same version.

## Trade-offs

- Pro: a bad release hurts 1 % of users for a few minutes, not everybody.
- Pro: rollback is automatic, driven by data rather than by a pager.
- Con: two versions run at once, so APIs, data and caches must be compatible
  both ways.
- Con: small stages need enough traffic for the error rate to mean anything
  (`min_requests`); a low-traffic service learns little at 1 %.
- Con: bucketing by user id says nothing about anonymous traffic.

## Public API

Module `designpatterns::microservices::canary`.

| Item | Meaning |
|---|---|
| `fnv1a32(key) -> u32` / `stable_bucket(key) -> u32` | The shared hash and bucket (`0..100`) |
| `CANARY_STAGES` | `[1, 5, 25, 50, 100]` |
| `CanaryRelease::new(stable, canary, threshold_per_mille, min_requests)` | Two closures; `Err(CanaryError::InvalidConfig)` for bad settings |
| `promote() -> Result<u32, _>` | Next stage, returns the new percent |
| `rollback() -> Result<(), _>` | Manual rollback |
| `route(user) -> &'static str` | `STABLE` or `CANARY` |
| `record(version, ok)` | Count one outcome yourself |
| `serve(&mut self, user, &Request) -> Response` | Route, call, record, answer |
| `state()` / `percent()` | `CanaryState::{Pending, Running, Complete, RolledBack}` and current percent |
| `metrics(version) -> Result<VersionMetrics, _>` / `stage_metrics()` | `VersionMetrics { requests, errors }` |

## Usage

```rust
use designpatterns::microservices::apigateway::{Request, Response};
use designpatterns::microservices::canary::{CanaryRelease, CanaryState, CANARY};

let mut release = CanaryRelease::new(
    |_: &Request| Response::new(200, "v1"),
    |_: &Request| Response::new(500, "v2"),
    100, // roll back above 10 % errors
    1,
)
.unwrap();
assert_eq!(release.promote(), Ok(1));
let user = (0..1000).map(|i| format!("user-{i}")).find(|u| release.route(u) == CANARY).unwrap();
assert_eq!(release.serve(&user, &Request::new("GET", "/")).status, 500);
assert_eq!(release.state(), CanaryState::RolledBack); // everyone is back on v1
```

## Common mistakes

- Picking users with a random number per request: a user flips between
  versions on every click.
- Using the language's built-in string hash (Rust's `HashMap` hasher is
  randomly seeded; other languages differ again) instead of a specified one.
- Hashing characters instead of UTF-8 bytes, or letting the hash go negative
  (Java `int`), so languages disagree on a user's bucket.
- Multiplying with `*` instead of `wrapping_mul`: FNV relies on wrap-around,
  and a Rust debug build panics on overflow.
- Comparing the rate with `>=`, which rolls back a canary that is exactly
  within its budget, or with floating point, which rounds.
- Keeping metrics across stages, so old failures roll back a fixed canary.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example microservices_canary
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
