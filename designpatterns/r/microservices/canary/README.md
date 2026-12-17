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
  `status < 500` as success (an error from `stop()` is a `502` failure) and returns the answer.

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

File `canary.R`; `featureflags.R` uses its `stable_bucket()`. Refused steps
signal class `canary_error`.

| Name | Meaning |
|---|---|
| `fnv1a32(text)` / `stable_bucket(key)` | The shared hash (a double, 0..2^32-1) and bucket (integer 0..99) |
| `CANARY_STAGES` | `c(1L, 5L, 25L, 50L, 100L)` |
| `CanaryRelease$new(stable, canary, threshold_per_mille, min_requests = 1L)` | Two handler functions |
| `$promote()` | Next stage, returns the new percent |
| `$rollback()` | Manual rollback |
| `$route(user_id)` | `STABLE` (`"stable"`) or `CANARY` (`"canary"`) |
| `$record(version, ok)` | Count one outcome yourself |
| `$serve(user_id, request)` | Route, call, record, answer |
| `$state()` / `$percent()` | One of `CanaryState` (`"PENDING"`, `"RUNNING"`, `"COMPLETE"`, `"ROLLED_BACK"`) and the current percent |
| `$metrics(version)` / `$stage_metrics()` | `list(requests, errors)` |

## Usage

```r
source("load_all.R")
release <- CanaryRelease$new(function(request) http_response(200L, "v1"),
                             function(request) http_response(500L, "v2"),
                             threshold_per_mille = 100) # roll back above 10 % errors
release$promote() # 1
user <- Find(function(u) release$route(u) == CANARY, sprintf("user-%d", 1:1000))
release$serve(user, list(method = "GET", path = "/"))$status # 500
release$state() # "ROLLED_BACK": everyone is back on v1
```

## Common mistakes

- Picking users with a random number per request: a user flips between
  versions on every click.
- Using the language's built-in string hash (R has no stable built-in one;
  each language's differs) instead of a specified one.
- Hashing characters instead of UTF-8 bytes, or letting the hash go negative
  (Java `int`), or, in R, multiplying doubles past 2^53 or calling
  `bitwXor()` on values above 2^31, so languages disagree on a user's bucket.
- Comparing the rate with `>=`, which rolls back a canary that is exactly
  within its budget, or with floating point, which rounds.
- Keeping metrics across stages, so old failures roll back a fixed canary.

## How to run

`canary.R` ends with a demo that exercises this lesson and prints each step; it sits in
an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/canary/canary.R
```
