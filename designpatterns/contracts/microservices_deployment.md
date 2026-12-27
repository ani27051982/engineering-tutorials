# Contract: microservices deployment patterns

Five lessons in category `microservices`: `sidecar`, `stranglerfig`,
`bluegreen`, `canary` and `featureflags`. All six languages implement the
same scenario with the same names (in each language's own casing:
`stable_bucket` in Python, Rust and R, `stableBucket` in Java and Node.js,
`StableBucket` in Go). Everything is in-process and deterministic: no clock,
no randomness, no threads, no network.

The reference implementation is
`tools/reference/designpatterns_microservices_deployment.py`; it writes
`designpatterns/fixtures/regression/<pattern>.json`. When this document and a
generated fixture disagree, the fixture wins.

## Shared vocabulary

* **Request / response.** The lessons reuse the request and response types of
  the `apigateway` lesson in each language (`Request`/`Response` in Python, Go
  and Rust, `GatewayRequest`/`GatewayResponse` in Java, plain
  `{method, path, headers, body}` / `{status, headers, body}` objects in
  Node.js, lists built by `http_response()` in R). A **handler** is a function
  from request to response (Java `ServiceHandler`, Go `apigateway.Handler`).
* **Failure.** A response with status `>= 500` is a failure. Where the
  language has exceptions or error returns, a handler that throws / returns an
  error is also a failure; fixtures never throw, so they use statuses only.
* **Header names.** `X-Request-Id` and `Authorization` (Python, Java, Go);
  lower-case `x-request-id` and `authorization` in Node.js, Rust and R,
  following each language's gateway lesson.
* **Errors.** `"error"` in a fixture means the operation must fail (exception,
  `Err`, error value or `stop()`); `null` means the operation returns nothing.

## Stable hashing (shared by `canary` and `featureflags`)

```
fnv1a32(text): h = 2166136261
               for each byte b of the UTF-8 encoding of text:
                   h = h XOR b
                   h = (h * 16777619) mod 2^32
               return h            (unsigned, 0 .. 4294967295)
stable_bucket(key) = fnv1a32(key) mod 100      (0 .. 99)
```

* Bytes, not characters: `"zoë"` hashes 4 bytes, `"日本"` 6 bytes.
* The result is unsigned. Java must not let a negative `int` reach `%`
  (use `Integer.remainderUnsigned` / `toUnsignedLong`); R must not multiply
  doubles past 2^53 (split the prime as `2^24 + 403`) and must not call
  `bitwXor` on values above 2^31 (only the low byte changes).
* The functions live in the `canary` lesson (`fnv1a32`, `stable_bucket`) and
  `featureflags` imports them, so both lessons always agree.
* Known values (also in `canary.json` → `hashes` and `featureflags.json` →
  `buckets`, checked by every language):

| key | fnv1a32 | bucket |
|---|---|---|
| `""` | 2166136261 | 61 |
| `"a"` | 3826002220 | 20 |
| `"foobar"` | 3214735720 | 20 |
| `"user-1"` | 4115888500 | 0 |
| `"user-42"` | 39875499 | 99 |
| `"zoë"` | 1125401212 | 12 |
| `"日本"` | 2670128721 | 21 |

## 1. `sidecar`

**Scenario.** An orders application handler that knows nothing about
cross-cutting concerns is deployed next to a `Sidecar` proxy. Every request
to the app goes through the sidecar, which adds the concerns; reconfiguring
the sidecar changes them while the app object stays the same.

**Names.** `Sidecar`, `SidecarConfig(auth_token, retry_idempotent)`,
`RouteMetrics(route, count, errors)`; methods `handle(request)`,
`reconfigure(config)`, `config()`, `metrics()`, `log()`.

**`handle(request)`**, in this order:

1. Request id: the request's own `X-Request-Id` (header name matched
   case-insensitively) if it is valid by the rule of `correlationid` (1 to 64
   characters, each in `[A-Za-z0-9._-]`), otherwise the next generated id. The
   default generator yields `req-1`, `req-2`, ... and advances only when an id
   is generated. A generator may be injected.
2. The forwarded request carries the request id and, when `auth_token` is
   non-empty, `Authorization: Bearer <auth_token>`, replacing any
   `Authorization` the caller sent (the platform owns the credential). With an
   empty token the caller's headers pass through unchanged.
3. Attempts: 2 when `retry_idempotent` is true and the method is exactly
   `GET`, otherwise 1. The second attempt happens only if the first was a
   failure (status `>= 500` or the app threw). There is no pause between the
   two attempts. POST, PUT, DELETE, ... are never retried.
4. If the last attempt threw, the sidecar answers `502` with body
   `app error: <message>` (languages without exceptions skip this).
5. The response gets the request id header.
6. Metrics: key `"<METHOD> <path>"`; `count` + 1 per request (not per
   attempt); `errors` + 1 when the final status is `>= 500`.
7. Log line: `"<request id> <METHOD> <path> -> <status> attempts=<n>"`. In the
   method and the path every space, control character (U+0000 to U+001F, U+007F
   to U+009F), U+2028 and U+2029 is written as `%XX` (upper-case hex, one per
   UTF-8 byte), so a request cannot forge a line.

`metrics()` is sorted by route string. `reconfigure` replaces the whole config
and affects only later requests.

**Fixture `sidecar.json`.** `cases[]` of `{name, config, steps, expected}`.
`config = {auth_token, retry_idempotent}`. A step is either
`{"op": "request", method, path, request_id, app_statuses}` (`request_id`
`""` = none sent) or `{"op": "reconfigure", auth_token, retry_idempotent}`.
The test's fake app returns the step's `app_statuses` in order, one per call
(past the end it repeats the last one; an empty list means `200`), and
records the `Authorization` header (`""` if absent) and request id it saw.
`expected = {results, log, metrics}`: `results[i]` is `null` for a
reconfigure step, else `{status, attempts, request_id, auth_seen}` where
`attempts` is how many times the app was called for that request and
`auth_seen` / `request_id` are what the app saw on its last call (the
response carries the same id). `metrics` is `[{route, count, errors}]`.

## 2. `stranglerfig`

**Scenario.** A legacy monolith is replaced route by route by a modern
service. A `StranglerRouter` sits in front of both.

**Names.** `StranglerRouter(legacy, modern)`, `RouteMode` (`SHADOW`,
`MIGRATED`; strings `shadow` / `migrated`), `LEGACY = "legacy"`,
`MODERN = "modern"`; methods `shadow(prefix)`, `migrate(prefix)`,
`rollback(prefix)`, `route(path)`, `handle(request)`, `mismatches()`,
`routes()`.

**Rules.**

* A prefix is valid when it starts with `/` and does not end with `/`, except
  `/` itself (the catch-all, "the strangling is complete").
* Matching is the API gateway's: `prefix == "/"`, `path == prefix` or `path`
  starts with `prefix + "/"`. The **longest** matching prefix decides the
  mode; no match means legacy.
* `migrate(prefix)`: invalid or already migrated → error; otherwise the
  prefix becomes `migrated` (from absent or from `shadow`).
* `shadow(prefix)`: invalid or already present in any mode → error.
* `rollback(prefix)`: prefix not present → error; otherwise it is removed
  (traffic goes back to legacy, or to the next shorter prefix's mode).
* `route(path)`: `"modern"` when the deciding mode is `migrated`, else
  `"legacy"` (shadowed routes are still answered by legacy).
* `handle(request)`: migrated → modern's response. Otherwise legacy's
  response. In shadow mode, and only for `GET` (shadowing a write would
  execute it twice), the modern service is also called; if its status or body
  differs from legacy's (or it threw), the line
  `"<METHOD> <path> legacy=<status>:<body> modern=<status>:<body>"` is
  appended to the mismatch log (`modern=error` when it threw). The response
  is always legacy's.
* `routes()`: `"<prefix>=<mode>"` sorted by prefix.

**Fixture `stranglerfig.json`.** `cases[]` of
`{name, modern_differs, modern_fails, ops, expected}`. Fakes: legacy answers
`200` with body `ok:<path>`; modern answers the same, except `200
ok:<path>:v2` for paths in `modern_differs` and `500 boom` for paths in
`modern_fails`. Ops: `["shadow"|"migrate"|"rollback", prefix]` → `null`;
`["route", path]` → `"legacy"`/`"modern"`; `["handle", method, path]` →
`"<status>:<body>"`; `["mismatches"]` → list; `["routes"]` → list;
`["modern_calls"]` → how many times the modern fake has been called (a test
harness op).

## 3. `bluegreen`

**Scenario.** Two identical environments, `blue` and `green`. Blue starts
live with the initial version; green starts empty. A new version is deployed
to whichever is idle, health-checked, and the router flips atomically.

**Names.** `BlueGreenDeployment(initial_version, initial_handler,
health_path = "/health")`, `BLUE = "blue"`, `GREEN = "green"`,
`DeploymentError`; methods `deploy(version, handler)`, `begin_switch()`,
`complete_switch()`, `abort_switch()`, `switch_over()`, `rollback()`,
`live()`, `idle()`, `version_of(env)`, `is_switching()`, `handle(request)`.

**Rules.**

* `deploy(version, handler)` → the idle environment's name. Error while a
  switch is in progress. Deploying overwrites the idle environment, which is
  the rollback target, so it also clears the rollback target.
* `begin_switch()` → the idle environment's name. Errors: a switch is already
  in progress; the idle environment is empty; the idle environment is
  unhealthy. Healthy means: its handler answers `GET <health_path>` with
  status `200` (a thrown error is unhealthy). On error nothing changes.
* `complete_switch()` → the new live name. Error when no switch is in
  progress. The flip is one assignment: the old live becomes the rollback
  target.
* `abort_switch()` → nothing. Error when no switch is in progress.
* Where the health check can overlap with other calls (Java, Node.js, Go), it
  runs without blocking `handle`; `is_switching()` is already true, and
  `complete_switch` and `abort_switch` are errors until the check has passed.
* `switch_over()` = `begin_switch()` then `complete_switch()`.
* `rollback()` → the new live name, with **no** health check (the old
  environment was serving a moment ago). Errors: a switch is in progress; no
  rollback target (never switched, or overwritten by a deploy). Afterwards
  the environment just left is the rollback target, so a second rollback
  rolls forward again.
* While a switch is in progress, traffic still goes to the old live side.
* `version_of(env)` → the version or `""` when empty; unknown name → error.

**Fixture `bluegreen.json`.** `cases[]` of
`{name, initial_version, unhealthy, ops, expected}`. The fake handler for
version `v` answers `/health` with `503` when `v` is in `unhealthy`, else
`200`; any other path gets `200` with body `v`. Ops: `["deploy", v]`,
`["begin_switch"]`, `["complete_switch"]`, `["switch_over"]`, `["rollback"]`
→ environment name; `["abort_switch"]` → `null`; `["live"]` → name;
`["version", env]` → version or `""`; `["is_switching"]` → bool;
`["serve", path]` → body of the live handler's response to `GET path`.

## 4. `canary`

**Scenario.** A new version (the canary) receives a growing share of users
while the old version (stable) serves the rest. The canary's error rate is
watched per stage; too many errors roll it back automatically.

**Names.** `fnv1a32`, `stable_bucket`, `CANARY_STAGES = [1, 5, 25, 50, 100]`,
`CanaryState` (`PENDING`, `RUNNING`, `COMPLETE`, `ROLLED_BACK`),
`VersionMetrics(requests, errors)`, `STABLE = "stable"`, `CANARY = "canary"`,
`CanaryRelease(stable, canary, threshold_per_mille, min_requests = 1)`;
methods `promote()`, `rollback()`, `percent()`, `state()`, `route(user_id)`,
`record(version, ok)`, `serve(user_id, request)`, `metrics(version)`,
`stage_metrics()`.

**Rules.**

* Construction: `threshold_per_mille` in `0..1000` and `min_requests >= 1`,
  else error. Starts `PENDING` at 0 %.
* `promote()` → the new percent: the next stage above the current percent.
  `RUNNING` for 1..50, `COMPLETE` at 100. Every promotion resets the stage
  metrics. Error from `COMPLETE` or `ROLLED_BACK` (a rolled-back release is
  finished; start a new one).
* `rollback()` → nothing; percent 0, state `ROLLED_BACK`. Error when already
  rolled back.
* `route(user_id)` → `"canary"` when `stable_bucket(user_id) < percent`, else
  `"stable"`. So a user who saw the canary at 5 % still sees it at 25 %.
* `record(version, ok)`: version must be `"stable"` or `"canary"`, else error.
  Adds to that version's cumulative metrics. A canary record also adds to the
  stage metrics, and then, only while `RUNNING`, if
  `stage_requests >= min_requests` and
  `stage_errors * 1000 > threshold_per_mille * stage_requests` (strictly
  greater, integer maths, no division), the release rolls back automatically.
  Stable outcomes never trigger a rollback. At `COMPLETE` the canary has
  replaced stable and is no longer watched.
* `serve(user_id, request)`: route, call that version's handler, record
  `ok = status < 500` (a thrown error records a failure and answers `502`),
  return the response.
* `metrics(version)` → `[requests, errors]`, cumulative; unknown version →
  error. `stage_metrics()` → the canary's `[requests, errors]` in the
  current stage.

**Fixture `canary.json`.** `stages`, `hashes` (`[{key, fnv1a32, bucket}]`)
and `cases[]` of `{name, config: {threshold_per_mille, min_requests},
canary_status, ops, expected}`. The fake stable handler answers `200` body
`stable`; the fake canary answers `canary_status` body `canary`. Ops:
`["promote"]` → percent; `["rollback"]`, `["record", version, ok]` → `null`;
`["percent"]`, `["state"]`, `["route", user]`; `["bucket", key]` →
`stable_bucket(key)`; `["serve", user]` → `"<body>:<status>"`;
`["metrics", version]` and `["stage_metrics"]` → `[requests, errors]`.

## 5. `featureflags`

**Scenario.** A flag store decides per user whether a feature is on, with a
fixed rule order, a kill switch and a percentage rollout.

**Names.** `FeatureFlags`, `FlagDefinition(name, enabled = true,
default_value = false, allowlist = [], denylist = [], rules = [],
rollout_percent = 0)`, `AttributeRule(attribute, equals, value)`,
`EvaluationContext(user_id = "", attributes = {})`,
`Evaluation(value, reason)`, `Reason` with the strings `kill_switch`,
`allowlist`, `denylist`, `rule`, `rollout`, `default`, `unknown_flag`;
methods `define(definition)`, `kill(name)`, `enable(name)`,
`set_rollout(name, percent)`, `evaluate(name, context, default)`,
`is_enabled(name, context, default = false)`.

**Evaluation order** (first match wins):

1. Unknown flag → `(default, unknown_flag)`, `default` being the caller's.
2. Kill switch: `enabled` is false → `(false, kill_switch)`.
3. Allowlist: non-empty user id in `allowlist` → `(true, allowlist)`.
   A user on both lists is allowed (the allowlist is checked first).
4. Denylist: non-empty user id in `denylist` → `(false, denylist)`.
5. Attribute rules in definition order: the first rule whose attribute is
   present in the context and equal (exact, case-sensitive string
   comparison) to `equals` → `(rule.value, rule)`.
6. Rollout: non-empty user id with
   `stable_bucket("<flag name>:<user id>") < rollout_percent` →
   `(true, rollout)`. Hashing the flag name too means two flags at 30 % do
   not pick the same 30 % of users.
7. Otherwise `(default_value, default)`, the flag's own default.

An empty user id (anonymous) never matches a list and is never in a rollout.

**Errors.** `define`: empty name, duplicate name or `rollout_percent` outside
`0..100`. `kill`, `enable`, `set_rollout`: unknown flag;
`set_rollout` also for a percent outside `0..100`. `evaluate` never fails.

**Fixture `featureflags.json`.** `reasons`, `buckets`
(`[{flag, user, key, fnv1a32, bucket}]`) and `cases[]` of
`{name, flags, ops, expected}`. `flags` are definitions
`{name, enabled, default_value, allowlist, denylist, rules: [{attribute,
equals, value}], rollout_percent}` applied with `define` before the ops. Ops:
`["evaluate", flag, user_id, {attributes}, default]` →
`{"value": bool, "reason": string}`; `["kill"|"enable", flag]`,
`["set_rollout", flag, percent]`, `["define", definition]` → `null`.
