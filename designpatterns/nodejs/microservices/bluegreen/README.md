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
  `beginSwitch` health-checks the idle side (`GET /health` must answer
  `200`; a crash counts as unhealthy) and reserves the switch;
  `completeSwitch` flips the live pointer in one assignment. `abortSwitch`
  cancels, and `switchOver` does both phases.
- While a switch is in progress, `deploy`, a second `beginSwitch` and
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

Module `microservices/bluegreen/blue-green.js`. Handlers may be sync or
async, so the steps that call one (`beginSwitch`, `switchOver`, `handle`)
return promises. `beginSwitch` reserves the switch *before* awaiting the
health check (so nothing can deploy over the side being checked) and releases
it if the check fails. Until the check has passed, `completeSwitch` and
`abortSwitch` throw.

| Member | Meaning |
|---|---|
| `new BlueGreenDeployment(initialVersion, initialHandler, {healthPath = '/health'}?)` | Blue live, green empty |
| `deploy(version, handler)` | Install on the idle side, return its name |
| `await beginSwitch()` / `completeSwitch()` / `abortSwitch()` | The two-phase switch |
| `await switchOver()` | Both phases |
| `rollback()` | Flip back without a health check |
| `live()`, `idle()`, `versionOf(env)`, `isSwitching()` | Inspect; `versionOf` returns `''` for an empty side |
| `await handle(request)` | Serve from the live side |
| `BLUE`, `GREEN`, `DeploymentError` | Names and the error class |

## Usage

```js
import { BlueGreenDeployment } from './microservices/bluegreen/blue-green.js';

const version = (name) => ({ path }) => ({ status: 200, body: path === '/health' ? 'ok' : name });

const bg = new BlueGreenDeployment('v1', version('v1'));
bg.deploy('v2', version('v2'));                         // 'green'; users still on v1
await bg.switchOver();                                  // 'green': health check, then one flip
(await bg.handle({ method: 'GET', path: '/orders' })).body; // 'v2'
bg.rollback();                                          // 'blue': instant, v1 never stopped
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

## How to run

`blue-green.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/bluegreen/blue-green.js
```
