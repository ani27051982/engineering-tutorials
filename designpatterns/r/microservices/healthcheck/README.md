# Health Check (liveness vs readiness) (R)

**What it is.** Two endpoints that answer two different questions for the
platform. **Liveness** (`/health/live`): "is this process itself broken?"
If so, the orchestrator restarts it. **Readiness** (`/health/ready`): "can
this instance serve requests right now?" If not, the load balancer stops
sending it traffic. An order service has components `database` and
`payments-api` (critical) and `recommendations` (non-critical).

Code: healthcheck.R.

## How it works

```text
readiness: run every registered check (in name order), each result cached for ttl_ms
  any critical component DOWN   -> DOWN      HTTP 503  (take me out of the load balancer)
  else any component DOWN       -> DEGRADED  HTTP 200  (serve, without the optional feature)
  else (also: no components)    -> UP        HTTP 200
liveness:  only the liveness probe (default: always UP), never the components, never cached
  UP -> 200, DOWN -> 503
```

* A check answers `UP` or `DOWN` with details. A check that throws or
  returns an error counts as `DOWN` with the error message as its details:
  one broken check never breaks the endpoint.
* Results are cached per component: reused while `now - checked_at <
  ttl_ms`, re-run at exactly `ttl_ms`; `ttl_ms = 0` disables caching.
  Probes arrive every few seconds from every load balancer, and checks
  (a query, a remote ping) can be expensive.
* Liveness **never** runs the component checks: if the database is down,
  restarting every instance fixes nothing and turns an outage into a
  restart storm.

Time comes from an injected clock. Behaviour matches
`fixtures/regression/healthcheck.json`.

## When to use it

* Any service run by an orchestrator or behind a load balancer (Kubernetes
  liveness/readiness probes, ECS/ALB target health, Consul checks).
* To publish internal resilience state: an open circuit breaker or a
  saturated bulkhead can be a non-critical component, so dashboards see
  DEGRADED while the instance keeps serving.

## Trade-offs

* **Pro:** traffic goes only to instances that can serve it; broken
  processes are replaced automatically; operators see *which* component is
  down.
* **Con:** a readiness check on a shared dependency can take **every**
  instance out at once (a total outage instead of degraded service). Mark
  only what the instance truly cannot work without as critical.
* Caching makes the report up to `ttl_ms` stale; no caching can overload the
  dependencies being checked.

## Public API

| Member | Meaning |
|---|---|
| `check_up(details = "")`, `check_down(details)`, `check_result(status, details)` | one check's answer: `list(status, details)` |
| `HealthChecker$new(clock, ttl_ms, liveness_probe = NULL)` | `stop()` for a negative TTL |
| `$register(name, critical, check)` | `stop()` on an empty or duplicate name |
| `$readiness()`, `$liveness()` | `list(status, http_status, components)`; components: name → `list(name, status, critical, details)` |

## Usage

```r
health <- HealthChecker$new(clock = function() 0, ttl_ms = 5000)
health$register("database", TRUE, function() check_up())
health$register("recommendations", FALSE, function() stop("engine timeout"))
ready <- health$readiness()
c(ready$status, ready$http_status)   # "DEGRADED" "200"
health$liveness()$http_status        # 200
```

## Common mistakes

* Liveness that checks dependencies (restart storms during an outage).
* Letting an exception in one check crash the endpoint (a 500 is read as
  "down" for the wrong reason).
* Marking optional features as critical.
* An off-by-one TTL (`<=`) that serves a stale result one tick too long.
* Expensive checks with no cache, run on every probe.
* A check with no timeout of its own. Checks run one after the other here, so
  one that hangs hangs the whole readiness answer; pass each a short limit
  (`../timeout`).

## How to run

`healthcheck.R` ends with a demo that exercises this lesson and prints each step; it
sits in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as
a script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/healthcheck/healthcheck.R
```
