# Blue/Green Deployment

**Run two identical environments; deploy to the idle one and switch traffic atomically.**
`blue` and `green` are identical environments. One is live and takes all
traffic, the other is idle. A new version is deployed to the idle side, its
health check must pass, and then the router flips in one step. The previous
version keeps running on the other side, so rolling back is just flipping
back, instantly and without a health check.

## How to run

`BlueGreenDeployment.java` has a `main` that runs this lesson on a small example and prints one line per step: v1 serves from blue, v2 is deployed to the idle green side without touching users, a health check gates the switch, one atomic flip moves all traffic, and rollback flips back instantly because blue was never stopped. A broken release fails its health check and the switch is refused.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.bluegreen.BlueGreenDeployment
# or without make:
mvn -q compile && java -cp target/classes microservices.bluegreen.BlueGreenDeployment
```

## How it works

- Blue starts live with the initial version; green starts empty.
- `deploy(version, handler)` installs a version on the idle side and returns
  its name. Because the idle side is also the rollback target, a deploy
  clears the rollback target.
- The switch has two phases so the in-between state is visible and guarded:
  `begin_switch` health-checks the idle side (`GET /health` must answer
  `200`; a crash counts as unhealthy) and reserves the switch;
  `complete_switch` flips the live pointer in one assignment. `abort_switch`
  cancels, and `switch_over` does both phases.
- While a switch is in progress, `deploy`, a second `begin_switch` and
  `rollback` are errors, and traffic still goes to the old side.
- `rollback` flips to the previous environment; a second rollback flips
  forward again.

The behaviour is pinned by `designpatterns/fixtures/regression/bluegreen.json`.

## When to use it

- You need zero-downtime releases and an instant, reliable rollback.
- The application can run twice side by side (stateless, or the database
  schema is compatible with both versions).
- A release should be verified on production infrastructure before users see it.

## Trade-offs

- Pro: users never see a half-deployed system; rollback is one flip.
- Pro: the new version is smoke-tested in its real environment first.
- Con: twice the infrastructure, at least during the release.
- Con: all users move at once; a bug that the health check misses hits
  everybody (a canary release limits that blast radius).
- Con: shared state (database schema, caches, in-flight sessions) must work
  with both versions; that is the hard part in practice.

## Public API

Package `microservices.bluegreen`.

| Member | Meaning |
|---|---|
| `BlueGreenDeployment(String initialVersion, ServiceHandler handler[, String healthPath])` | Blue live, green empty; health path defaults to `/health` |
| `String deploy(String version, ServiceHandler handler)` | Install on the idle side |
| `String beginSwitch()`, `String completeSwitch()`, `void abortSwitch()` | The two-phase switch |
| `String switchOver()` | Both phases |
| `String rollback()` | Flip back without a health check |
| `live()`, `idle()`, `versionOf(env)`, `isSwitching()` | Inspect; `versionOf` returns `""` for an empty side |
| `GatewayResponse handle(GatewayRequest)` | Serve from the live side (it is a `ServiceHandler`) |
| `BLUE`, `GREEN`, `DeploymentException` | Names and the error (an `IllegalStateException`) |

All state is guarded by one lock, so the flip is atomic for concurrent callers.
`beginSwitch` reserves the switch under the lock and runs the health check
*without* it (a slow check must not block live traffic); until the check has
passed, `completeSwitch` and `abortSwitch` throw.

## Usage

```java
Function<String, ServiceHandler> version = name -> r ->
        GatewayResponse.of(200, r.path().equals("/health") ? "ok" : name);

BlueGreenDeployment bg = new BlueGreenDeployment("v1", version.apply("v1"));
bg.deploy("v2", version.apply("v2"));          // "green"; users still on v1
bg.switchOver();                               // health check, then one flip -> "green"
bg.handle(GatewayRequest.get("/orders"));      // body "v2"
bg.rollback();                                 // "blue": instant, v1 never stopped
```

## Common mistakes

- Switching without a health check, or treating a crashing health check as
  "not unhealthy".
- Setting the "switch in progress" flag before the health check and not
  clearing it when the check fails, which leaves the deployment stuck.
- Deploying to the idle side after a switch and still believing a rollback
  returns to the old, known-good version.
- Flipping traffic in several steps (per server, per route) and calling it
  atomic.
- Database migrations that the old version cannot run against, which turns
  the instant rollback into an outage.
- A health check without a [timeout](../timeout/README.md) of its own: until it
  answers, deploy, abort and rollback are refused too.
