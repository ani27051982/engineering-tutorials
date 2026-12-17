# Singleton (Node.js)

**What it is.** A class that has exactly one instance and one global access
point to it. Here: `AppConfig`, the process-wide configuration.

**When to use it.** Something is truly one-per-process (configuration loaded
at start-up, a connection pool, a metrics registry) *and* passing it around
explicitly would be awkward. That is rarer than it looks.

## Trade-offs

| Pros | Cons |
|---|---|
| One shared instance, created lazily on first use | Hidden global state: any code can change it |
| No duplicated expensive setup | Tests leak state into each other unless you reset it |
| Simple access from anywhere | Callers cannot be handed a fake: hard to unit-test |

**Why singletons hurt testability.** A function that calls
`AppConfig.getInstance()` has a dependency you cannot see in its signature
and cannot replace. Prefer `function startServer(config)` and call
`getInstance()` once, at the top of the program. The class offers
`AppConfig.resetForTesting()` for tests that cannot avoid it; production code
must never call it.

**Node.js notes.** An ES module is evaluated once and cached, so
`export const config = {...}` is already a singleton. The class makes the
pattern explicit (hidden constructor via a module-private `Symbol`, lazy
creation). JavaScript runs your code on one thread, so lazy creation cannot
race; each worker thread gets its own module graph and therefore its own
instance.

## API

| Member | Description |
|---|---|
| `AppConfig.getInstance()` | the shared instance (created on first call) |
| `AppConfig.resetForTesting()` | test-only: forget the instance |
| `AppConfig.instancesCreated` | how many instances were ever built |
| `get(key)` / `set(key, value)` / `has(key)` | settings; unknown key → `RangeError` |
| `toJSON()` | plain-object copy |
| `new AppConfig()` | throws `TypeError` |

## Usage

```js
import { AppConfig } from './app-config.js';

const config = AppConfig.getInstance();
config.set('logLevel', 'debug');
AppConfig.getInstance().get('logLevel'); // 'debug' (same object)
```

## Common mistakes

- Reaching for a singleton when a parameter would do.
- Forgetting to reset it between tests, so test order changes results.
- Exporting the instance *and* the class with a public constructor, which
  lets callers create a second "singleton".

## How to run

`app-config.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node creational/singleton/app-config.js
```
