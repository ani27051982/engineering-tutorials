# Blue/Green Deployment

**Run two identical environments; deploy to the idle one and switch traffic atomically.**
`blue` and `green` are identical environments. One is live and takes all
traffic, the other is idle. A new version is deployed to the idle side, its
health check must pass, and then the router flips in one step. The previous
version keeps running on the other side, so rolling back is just flipping
back, instantly and without a health check.

## How it works

- Blue starts live with the initial version; green starts empty.
- `Deploy(version, handler)` installs a version on the idle side and returns
  its name. Because the idle side is also the rollback target, a deploy
  clears the rollback target.
- The switch has two phases so the in-between state is visible and guarded:
  `BeginSwitch` health-checks the idle side (`GET /health` must answer
  `200`; an error counts as unhealthy) and reserves the switch;
  `CompleteSwitch` flips the live pointer in one assignment. `AbortSwitch`
  cancels, and `SwitchOver` does both phases.
- While a switch is in progress, `Deploy`, a second `BeginSwitch` and
  `Rollback` are errors, and traffic still goes to the old side.
- `Rollback` flips to the previous environment; a second rollback flips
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

Package `tutorials/designpatterns/microservices/bluegreen`. `*BlueGreenDeployment`
is an `apigateway.Handler` and is safe for concurrent use. `BeginSwitch`
reserves the switch under the lock, runs the health check *without* it (a
slow check must not block traffic) and releases the reservation if the check
fails, so nothing can deploy over the side being checked. Until the check has
passed, `CompleteSwitch` and `AbortSwitch` return `ErrHealthCheckRunning`.

| Member | Meaning |
|---|---|
| `New(initialVersion, initialHandler, healthPath)` | Blue live, green empty; `""` = `DefaultHealthPath` (`/health`) |
| `Deploy(version, handler) (string, error)` | Install on the idle side, return its name |
| `BeginSwitch() (string, error)` / `CompleteSwitch() (string, error)` / `AbortSwitch() error` | The two-phase switch |
| `SwitchOver() (string, error)` | Both phases |
| `Rollback() (string, error)` | Flip back without a health check |
| `Live()`, `Idle()`, `VersionOf(env)`, `IsSwitching()` | Inspect; `VersionOf` returns `""` for an empty side |
| `Handle(req) (Response, error)` | Serve from the live side |
| `Blue`, `Green` | Environment names |
| `*DeploymentError` | Error type; sentinels `ErrSwitchInProgress`, `ErrNoSwitch`, `ErrHealthCheckRunning`, `ErrNothingDeployed`, `ErrUnhealthy`, `ErrNoRollbackTarget`, `ErrUnknownEnvironment` (use `errors.Is`) |

## Usage

```go
version := func(name string) apigateway.Handler {
	return apigateway.HandlerFunc(func(r apigateway.Request) (apigateway.Response, error) {
		if r.Path == "/health" {
			return apigateway.Response{Status: 200, Body: "ok"}, nil
		}
		return apigateway.Response{Status: 200, Body: name}, nil
	})
}
d := bluegreen.New("v1", version("v1"), "")
d.Deploy("v2", version("v2"))  // "green"; users still on v1
d.SwitchOver()                  // "green": health check, then one flip
resp, _ := d.Handle(apigateway.Request{Method: "GET", Path: "/orders"}) // resp.Body == "v2"
d.Rollback()                    // "blue": instant, v1 never stopped
```

## Common mistakes

- Switching without a health check, or treating a health check that returns an error as
  "not unhealthy".
- Setting the "switch in progress" flag before the health check and not
  clearing it when the check fails, so the deployment is stuck.
- Deploying to the idle side after a switch and still believing a rollback
  returns to the old, known-good version.
- Flipping traffic in several steps (per server, per route) and calling it
  atomic.
- Database migrations that the old version cannot run against, which turns
  the instant rollback into an outage.
- A health check without a [timeout](../timeout/README.md) of its own: until it
  answers, deploy, abort and rollback are refused too.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/bluegreen/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
