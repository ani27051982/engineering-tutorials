# Canary Release

**Send a growing share of users to the new version, watch its errors, and roll back automatically.**
Like the canary that warned miners, a small group of users meets the new
version first. A `CanaryRelease` routes each user by a stable bucket of their
id, promotes the canary through 1, 5, 25, 50 and 100 percent, keeps metrics
per version and rolls back to 0 percent by itself when the canary's error rate
in the current stage exceeds a threshold.

## How it works

- **Stable bucket.** `stableBucket(userId) = fnv1a32(userId) mod 100`,
  FNV-1a 32-bit over the UTF-8 bytes (offset basis 2166136261, prime
  16777619, arithmetic mod 2^32). The same id gives the same bucket in every
  process and every language; a language's built-in string hash would not.
- **Routing.** A user is on the canary when their bucket is below the current
  percentage. Their version never flips between requests, and the canary
  group only grows from stage to stage.
- **Stages.** `promote` moves PENDING (0 %) to RUNNING at 1, 5, 25, 50 and to
  COMPLETE at 100, and resets the stage metrics each time.
- **Automatic rollback.** Every canary outcome is recorded. While RUNNING,
  once the stage has at least `minRequests` canary requests and
  `stageErrors * 1000 > thresholdPerMille * stageRequests` (integers, no
  division, strictly greater), the release goes to ROLLED_BACK at 0 %. Stable
  errors never count against the canary; at COMPLETE the canary has replaced
  stable and is no longer judged.
- `serve(userId, request)` routes, calls the version, records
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
  (`minRequests`); a low-traffic service learns little at 1 %.
- Con: bucketing by user id says nothing about anonymous traffic.

## Public API

Module `microservices/canary/canary-release.js`; the hash lives in
`microservices/canary/stable-hash.js` (re-exported by the release module) so
that the feature-flag lesson can import it. `Math.imul` keeps the 32-bit
multiplication exact (a plain `*` loses bits beyond 2^53) and `>>> 0` keeps
the result unsigned.

| Member | Meaning |
|---|---|
| `fnv1a32(text)`, `stableBucket(key)` | FNV-1a 32-bit over UTF-8; bucket 0..99 |
| `CANARY_STAGES` | `[1, 5, 25, 50, 100]` (frozen) |
| `new CanaryRelease(stable, canary, thresholdPerMille, minRequests = 1)` | Two handlers; throws `CanaryError` for bad settings |
| `promote()` / `rollback()` | Next stage (returns the percent) / back to 0 % |
| `percent()`, `state()` | `CanaryState.PENDING`, `RUNNING`, `COMPLETE`, `ROLLED_BACK` |
| `route(userId)` | `STABLE` (`'stable'`) or `CANARY` (`'canary'`) |
| `record(version, ok)` | Count an outcome; may roll back |
| `await serve(userId, request)` | Route, call, record |
| `metrics(version)`, `stageMetrics()` | `VersionMetrics {requests, errors}` |

## Usage

```js
import { CanaryRelease, stableBucket } from './microservices/canary/canary-release.js';

const release = new CanaryRelease(
  () => ({ status: 200, body: 'v1' }),
  () => ({ status: 500, body: 'v2' }),
  50, // per mille
);
release.promote();                               // 1 %
stableBucket('user-1');                          // 0, so user-1 is in the first 1 %
release.route('user-1');                         // 'canary'
await release.serve('user-1', { method: 'GET', path: '/' }); // 1 error in 1 request > 5 %
release.state();                                 // 'ROLLED_BACK'; release.percent() === 0
```

## Common mistakes

- Picking users with a random number per request: a user flips between
  versions on every click.
- Using the language's built-in string hash (or an ad-hoc one, different in every language) instead of a specified one.
- Hashing characters instead of UTF-8 bytes, or letting the hash go negative
  (Java `int`), so languages disagree on a user's bucket.
- Comparing the rate with `>=`, which rolls back a canary that is exactly
  within its budget, or with floating point, which rounds.
- Keeping metrics across stages, so old failures roll back a fixed canary.

## How to run

`canary-release.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/canary/canary-release.js
```
