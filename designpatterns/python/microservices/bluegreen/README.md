# Blue/Green Deployment

**Run two identical environments; deploy to the idle one and switch traffic atomically.**
`blue` and `green` are identical environments. One is live and takes all
traffic, the other is idle. A new version is deployed to the idle side, its
health check must pass, and then the router flips in one step. The previous
version keeps running on the other side, so rolling back is just flipping
back, instantly and without a health check.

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
- The class takes no lock: one thread or one release script drives the switch.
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

Module `microservices.bluegreen` (file `blue_green.py`).

| Member | Meaning |
|---|---|
| `BlueGreenDeployment(initial_version, initial_handler, health_path="/health")` | Blue live, green empty |
| `deploy(version, handler) -> str` | Install on the idle side, return its name |
| `begin_switch() -> str` / `complete_switch() -> str` / `abort_switch()` | The two-phase switch |
| `switch_over() -> str` | Both phases |
| `rollback() -> str` | Flip back without a health check |
| `live()`, `idle()`, `version_of(env)`, `is_switching()` | Inspect; `version_of` returns `""` for an empty side |
| `handle(request) -> Response` | Serve from the live side |
| `BLUE`, `GREEN`, `DeploymentError` | Names and the error (a `RuntimeError`) |

## Usage

```python
from microservices.apigateway import Request, Response
from microservices.bluegreen import BlueGreenDeployment

def version(name: str):
    return lambda request: Response(200, "ok" if request.path == "/health" else name)

bg = BlueGreenDeployment("v1", version("v1"))
assert bg.deploy("v2", version("v2")) == "green"    # users still on v1
assert bg.switch_over() == "green"                  # health check, then one flip
assert bg.handle(Request("GET", "/orders")).body == "v2"
assert bg.rollback() == "blue"                      # instant: v1 never stopped
```

## Common mistakes

- Switching without a health check, or treating a crashing health check as
  "not unhealthy".
- Setting the "switch in progress" flag before the health check, so a failed
  check leaves the deployment stuck.
- Deploying to the idle side after a switch and still believing a rollback
  returns to the old, known-good version.
- Flipping traffic in several steps (per server, per route) and calling it
  atomic.
- Database migrations that the old version cannot run against, which turns
  the instant rollback into an outage.

## How to run

The `main()` at the end of [blue_green.py](blue_green.py) is a runnable demo
(deploy to the idle side, health-check, switch atomically, roll back, refuse an
unhealthy version); run it from the language folder:

```bash
cd designpatterns/python
python3 -m microservices.bluegreen.blue_green
```
