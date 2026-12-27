# Health Check (liveness vs readiness) (Java)

**What it is.** Two endpoints that answer two different questions for the
platform. **Liveness** (`/health/live`): "is this process itself broken?"
If so, the orchestrator restarts it. **Readiness** (`/health/ready`): "can
this instance serve requests right now?" If not, the load balancer stops
sending it traffic. An order service has components `database` and
`payments-api` (critical) and `recommendations` (non-critical).

Code: HealthChecker.java, HealthReport.java, ComponentHealth.java, CheckResult.java, HealthStatus.java.

## How to run

`HealthChecker.java` has a `main` that runs this lesson on a small example and prints one line per step: liveness answers "is the process alive" and ignores dependencies, readiness aggregates the registered checks (a failing non-critical check makes it DEGRADED but still 200, a failing critical one DOWN and 503), results are cached for the TTL, and a check that throws counts as DOWN.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.healthcheck.HealthChecker
# or without make:
mvn -q compile && java -cp target/classes microservices.healthcheck.HealthChecker
```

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
| `HealthStatus` | `UP`, `DEGRADED`, `DOWN` |
| `CheckResult.up(details)`, `CheckResult.down(details)` | one check's answer |
| `new HealthChecker(clock, ttlMillis)` / `(clock, ttlMillis, Supplier<CheckResult> livenessProbe)` | negative TTL throws |
| `register(name, critical, Supplier<CheckResult> check)` | empty or duplicate name throws |
| `HealthReport readiness()`, `HealthReport liveness()` | record `(status, httpStatus, components)`; components map name → `ComponentHealth(name, status, critical, details)` |

## Usage

```java
HealthChecker health = new HealthChecker(System::currentTimeMillis, 5_000);
health.register("database", true, () -> db.ping() ? CheckResult.up("") : CheckResult.down("no ping"));
health.register("recommendations", false, () -> breaker.state() == CircuitState.OPEN
        ? CheckResult.down("circuit open") : CheckResult.up(""));
HealthReport ready = health.readiness();   // ready.httpStatus(): 200 for UP and DEGRADED, 503 for DOWN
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
