# Canary Release

**Send a growing share of users to the new version, watch its errors, and roll back automatically.**
Like the canary that warned miners, a small group of users meets the new
version first. A `CanaryRelease` routes each user by a stable bucket of their
id, promotes the canary through 1, 5, 25, 50 and 100 percent, keeps metrics
per version and rolls back to 0 percent by itself when the canary's error rate
in the current stage exceeds a threshold.

## How it works

- **Stable bucket.** `StableBucket(userID) = FNV1a32(userID) mod 100`,
  FNV-1a 32-bit over the UTF-8 bytes (offset basis 2166136261, prime
  16777619, arithmetic mod 2^32). The same id gives the same bucket in every
  process and every language; a language's built-in string hash would not.
- **Routing.** A user is on the canary when their bucket is below the current
  percentage. Their version never flips between requests, and the canary
  group only grows from stage to stage.
- **Stages.** `Promote` moves PENDING (0 %) to RUNNING at 1, 5, 25, 50 and to
  COMPLETE at 100, and resets the stage metrics each time.
- **Automatic rollback.** Every canary outcome is recorded. While RUNNING,
  once the stage has at least `minRequests` canary requests and
  `stageErrors * 1000 > thresholdPerMille * stageRequests` (integers, no
  division, strictly greater), the release goes to ROLLED_BACK at 0 %. Stable
  errors never count against the canary; at COMPLETE the canary has replaced
  stable and is no longer judged.
- `Serve(userID, req)` routes, calls the version, records
  `status < 500` as success (a handler error is a `502` failure) and returns the answer.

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
  (`minRequests`); a low-traffic service learns little at 1 %.
- Con: bucketing by user id says nothing about anonymous traffic.

## Public API

Package `tutorials/designpatterns/microservices/canary` (files `stablehash.go`
and `canary.go`); `featureflags` imports the hash from here. `uint32`
arithmetic wraps mod 2^32 by itself, so the hash is four lines. The release
is safe for concurrent use; handlers run without its lock.

| Member | Meaning |
|---|---|
| `FNV1a32(text) uint32`, `StableBucket(key) int` | FNV-1a 32-bit over UTF-8; bucket 0..99 |
| `CanaryStages` | `[...]int{1, 5, 25, 50, 100}` (an array, so callers get a copy) |
| `New(stable, canary, thresholdPerMille, minRequests) (*CanaryRelease, error)` | Two handlers; `ErrInvalidConfig` for bad settings |
| `Promote() (int, error)` / `Rollback() error` | Next stage / back to 0 %; `ErrFinished`, `ErrAlreadyRolledBack` |
| `Percent()`, `State()` | `CanaryState`: `Pending`, `Running`, `Complete`, `RolledBack` (`String()` gives `PENDING`, ...) |
| `Route(userID) string` | `Stable` (`"stable"`) or `Canary` (`"canary"`) |
| `Record(version, ok) error` | Count an outcome; may roll back; `ErrUnknownVersion` |
| `Serve(userID, req) (Response, error)` | Route, call, record; the error is `nil` |
| `Metrics(version) (VersionMetrics, error)`, `StageMetrics()` | `VersionMetrics{Requests, Errors}` |

## Usage

```go
answer := func(status int, body string) apigateway.Handler {
	return apigateway.HandlerFunc(func(apigateway.Request) (apigateway.Response, error) {
		return apigateway.Response{Status: status, Body: body}, nil
	})
}
release, _ := canary.New(answer(200, "v1"), answer(500, "v2"), 50, 1)
release.Promote()                  // 1 %
canary.StableBucket("user-1")      // 0, so user-1 is in the first 1 %
release.Route("user-1")            // "canary"
release.Serve("user-1", apigateway.Request{Method: "GET", Path: "/"}) // 1 error in 1 request > 5 %
release.State()                    // canary.RolledBack; release.Percent() == 0
```

## Common mistakes

- Picking users with a random number per request: a user flips between
  versions on every click.
- Using the language's built-in string hash (Go's map hash is seeded per
  process; other languages differ again) instead of a specified one.
- Hashing characters instead of UTF-8 bytes, or ranging over a `string` (runes) instead of
  `[]byte`, so languages disagree on a user's bucket.
- Comparing the rate with `>=`, which rolls back a canary that is exactly
  within its budget, or with floating point, which rounds.
- Keeping metrics across stages, so old failures roll back a fixed canary.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/canary/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
