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
  `200`; an error counts as unhealthy) and reserves the switch;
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

File `bluegreen.R`. Environments are the constants `BLUE` (`"blue"`) and
`GREEN` (`"green"`); refused steps signal an error of class
`deployment_error`.

| Name | Meaning |
|---|---|
| `BlueGreenDeployment$new(initial_version, initial_handler, health_path = "/health")` | Version live on blue, green empty |
| `$deploy(version, handler)` | Puts a version on the idle side; returns that side |
| `$begin_switch()` / `$complete_switch()` / `$switch_over()` | The two phases, or both; return the new live side |
| `$abort_switch()` | Cancel a begun switch |
| `$rollback()` | Flip back to the previous side, no health check |
| `$live()` / `$idle()` / `$version_of(env)` / `$is_switching()` | Inspect (`version_of` gives `""` for an empty side) |
| `$handle(request)` | Serve from the live side |

## Usage

```r
source("load_all.R")
service <- function(name) {
  function(request) http_response(200L, if (request$path == "/health") "ok" else name)
}
deployment <- BlueGreenDeployment$new("v1", service("v1"))
deployment$deploy("v2", service("v2"))      # "green"
deployment$switch_over()                    # "green": health check, then one flip
deployment$handle(list(path = "/"))$body    # "v2"
deployment$rollback()                       # "blue": instant, v1 never stopped
```

## Common mistakes

- Switching without a health check, or treating a health check that calls `stop()` as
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

`bluegreen.R` ends with a demo that exercises this lesson and prints each step; it sits
in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/bluegreen/bluegreen.R
```
