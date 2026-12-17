# Singleton (Go)

**What it is.** A type with exactly one instance per process and a global way
to reach it. Here: `AppConfig`, created lazily on the first `Instance()` call.

**When to use it.** Truly process-wide resources where two copies would be a
bug: a configuration loaded once, a metrics registry, a connection pool. Even
then, prefer creating the value in `main` and passing it down.

## Trade-offs

| Pro | Con |
|---|---|
| One place to create and find the object | Global mutable state: tests leak into each other and cannot run in parallel |
| Lazy: no cost if never used | Hides dependencies (a function calling `Instance()` does not say so in its signature) |
| `sync.Once` makes first use thread-safe | Needs a test-only reset hook, which is itself a smell |

## API

```go
func Instance() *AppConfig            // lazy, thread-safe, always the same pointer
func (c *AppConfig) Get(key string) (string, bool)
func (c *AppConfig) Set(key, value string)
func (c *AppConfig) Keys() []string   // sorted
func CreatedCount() int64             // constructor runs since last reset (for tests)
func ResetForTesting()                // TEST-ONLY, not concurrency-safe
```

## Usage

```go
cfg := singleton.Instance()
cfg.Set("log.level", "debug")
level, _ := singleton.Instance().Get("log.level") // "debug": same object
```

## Common mistakes

* `if instance == nil { instance = new(...) }` without a lock: a data race that
  can build two instances. Use `sync.Once`.
* Exposing the settings map directly: callers then mutate it without the lock.
* Using the singleton deep inside business logic. Pass `*AppConfig` as a
  parameter instead; the tests in this folder need `ResetForTesting` exactly
  because global state is hard to isolate.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./creational/singleton/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
