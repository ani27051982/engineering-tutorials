# Canary Release

**Send a growing share of users to the new version, watch its errors, and roll back automatically.**
Like the canary that warned miners, a small group of users meets the new
version first. A `CanaryRelease` routes each user by a stable bucket of their
id, promotes the canary through 1, 5, 25, 50 and 100 percent, keeps metrics
per version and rolls back to 0 percent by itself when the canary's error rate
in the current stage exceeds a threshold.

## How to run

`CanaryRelease.java` has a `main` that runs this lesson on a small example and prints one line per step: users are placed in stable FNV-1a buckets 0..99, so the same user always sees the same version. A healthy canary is promoted through the stages 1, 5, 25, 50, 100 % (the share of 200 users on the canary is counted at each stage); a broken canary is rolled back automatically once its error rate passes the threshold.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.canary.CanaryRelease
# or without make:
mvn -q compile && java -cp target/classes microservices.canary.CanaryRelease
```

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
  `status < 500` as success (a crash is a `502` failure) and returns the answer.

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

Package `microservices.canary`.

| Type / member | Meaning |
|---|---|
| `StableHash.fnv1a32(String) -> long`, `StableHash.stableBucket(String) -> int` | FNV-1a 32-bit over UTF-8, unsigned; bucket 0..99 |
| `CanaryRelease.STAGES` | `List.of(1, 5, 25, 50, 100)` |
| `CanaryRelease(stable, canary, int thresholdPerMille[, int minRequests])` | Throws `CanaryException` for bad settings |
| `int promote()`, `void rollback()` | Next stage / back to 0 % |
| `int percent()`, `CanaryState state()` | `PENDING`, `RUNNING`, `COMPLETE`, `ROLLED_BACK` |
| `String route(String userId)` | `CanaryRelease.STABLE` or `CanaryRelease.CANARY` |
| `void record(String version, boolean ok)` | Count an outcome; may roll back |
| `GatewayResponse serve(String userId, GatewayRequest)` | Route, call, record |
| `VersionMetrics metrics(String version)`, `stageMetrics()` | `record VersionMetrics(int requests, int errors)` |

Java pitfalls handled here: bytes are signed (`b & 0xFF`), the `int` hash
overflows exactly like `mod 2^32` but must be read unsigned
(`Integer.toUnsignedLong`), and the rate check uses `long` maths.

## Usage

```java
CanaryRelease release = new CanaryRelease(
        r -> GatewayResponse.of(200, "v1"), r -> GatewayResponse.of(500, "v2"), 50);
release.promote();                                   // 1 %
StableHash.stableBucket("user-1");                   // 0, so user-1 is in the first 1 %
release.route("user-1");                             // "canary"
release.serve("user-1", GatewayRequest.get("/"));    // 1 error in 1 request > 5 %
release.state();                                     // ROLLED_BACK, percent() == 0
```

## Common mistakes

- Picking users with a random number per request: a user flips between
  versions on every click.
- Using the language's built-in string hash (randomised per process in
  Python, different in every language) instead of a specified one.
- Hashing characters instead of UTF-8 bytes, or letting the hash go negative
  (Java `int`), so languages disagree on a user's bucket.
- Comparing the rate with `>=`, which rolls back a canary that is exactly
  within its budget, or with floating point, which rounds.
- Keeping metrics across stages, so old failures roll back a fixed canary.
