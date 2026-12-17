# Singleton (R)

**What it is.** A class that has exactly one instance per process, reached through
one global access point. Here: `AppConfig`, the application's settings, reached via
`get_app_config()`.

**When to use it.** Something is truly unique per process and expensive or wrong to
duplicate: a configuration snapshot, a connection pool, a logger. If you only want
"one shared object", passing it as an argument (dependency injection) is usually better.

## Trade-offs

| Pros | Cons |
|---|---|
| One shared instance, created lazily on first use | Hidden global state: any function can read or change it |
| No need to pass the object everywhere | Tests leak into each other unless you reset it |
| | Hard to substitute a fake in tests (no seam) |
| | "One per process": parallel workers each get their own |

**Why singletons hurt testability.** A test that sets `cfg$set("pricing", "bulk")` changes
the result of every later test that reads the config, so tests pass or fail depending
on order. This file therefore offers `reset_app_config_for_tests()`, which tests call
first. Production code must never call it.

**R notes.** R has no private constructors, so `AppConfig$new()` checks a secret token
(an environment, compared by identity) and fails without it. R runs R code on one
thread, so lazy creation cannot race; `parallel`/`callr` workers are separate
processes with separate singletons.

## API

| Function / method | Purpose |
|---|---|
| `get_app_config()` | The singleton (created on first call) |
| `cfg$get(key, default = NULL)` | Read a setting |
| `cfg$set(key, value)` | Write a setting (chainable) |
| `cfg$unset(key)`, `cfg$has(key)`, `cfg$keys()` | Remove, test, list |
| `reset_app_config_for_tests()` | Test-only: forget the instance |
| `AppConfig$new()` | Fails with `singleton_construction_error` |

## Usage

```r
source("load_all.R")
cfg <- get_app_config()
cfg$set("log_level", "DEBUG")
get_app_config()$get("log_level")  # "DEBUG": same object
```

## Common mistakes

* Creating a second instance by bypassing the access point (prevented here by the token).
* Forgetting to reset between tests, so test order matters.
* Using a singleton to avoid thinking about dependencies; pass objects instead where you can.
* Assuming the singleton is shared across `parallel::mclapply` workers. It is not.

## How to run

`singleton.R` ends with a demo that exercises this lesson and prints each step; it sits
in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript creational/singleton/singleton.R
```
