# Health Check (liveness vs readiness) (Node.js)

**What it is.** Two endpoints that answer two different questions for the
platform. **Liveness** (`/health/live`): "is this process itself broken?"
If so, the orchestrator restarts it. **Readiness** (`/health/ready`): "can
this instance serve requests right now?" If not, the load balancer stops
sending it traffic. An order service has components `database` and
`payments-api` (critical) and `recommendations` (non-critical).

Code: health-check.js.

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
| `up(details = '')`, `down(details)` | one check's answer |
| `new HealthChecker({ now, ttlMs, livenessProbe = () => up() })` | negative TTL throws |
| `register(name, critical, check)` | `check` may be async; empty or duplicate name throws |
| `await readiness()`, `await liveness()` | `{ status, httpStatus, components }`; components map name → `{ name, status, critical, details }` |

## Usage

```js
import { HealthChecker, up, down } from './health-check.js';

const health = new HealthChecker({ now: Date.now, ttlMs: 5000 });
health.register('database', true, async () => ((await db.ping()) ? up() : down('no ping')));
health.register('recommendations', false, () => (breaker.state === 'OPEN' ? down('circuit open') : up()));
const ready = await health.readiness();
res.writeHead(ready.httpStatus).end(JSON.stringify(ready)); // 200 UP/DEGRADED, 503 DOWN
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

`health-check.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/healthcheck/health-check.js
```
