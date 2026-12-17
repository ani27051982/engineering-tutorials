# Proxy (Rust)

**Concept.** A stand-in with the **same interface** as the real object that
adds a concern on the way through. Two proxies in front of a slow
`DataService`:

* `CachingProxy` returns remembered answers without calling the backend.
* `AccessControlProxy` rejects callers that are not allow-listed, before any
  backend call.

Both implement `DataService`, so they stack.

**When to use.** Caching, access control, lazy loading, rate limiting,
remote access: anything that should be transparent to the caller.

## Trade-offs

* Pro: concerns are added without touching the real service or the callers.
* Con: caches go stale (need invalidation); a proxy can hide latency or
  failures the caller should know about.
* Here errors are **not** cached, so a record created after a miss is found.
* `fetch` takes `&mut self` so the mutation of caches and counters is
  visible in the signature (no hidden `RefCell`).

## API

| Item | Meaning |
|---|---|
| `trait DataService { fn fetch(&mut self, key) -> Result<String, DataError> }` | shared interface |
| `SlowDataService::{new, call_count, update}` | real subject, counts backend calls |
| `CachingProxy::{new, hits, misses, invalidate, inner, inner_mut}` | caching proxy |
| `AccessControlProxy::{new(inner, caller, allowed), set_caller, inner}` | protection proxy |

## Usage

```rust
use designpatterns::structural::proxy::*;

let mut svc = CachingProxy::new(SlowDataService::new(&[("user:1", "Ann")]));
svc.fetch("user:1")?;
svc.fetch("user:1")?;
assert_eq!(svc.inner().call_count(), 1); // the second read was a cache hit
```

## Common mistakes

* Caching errors (negative caching) without an expiry.
* Checking access *after* calling the backend, which leaks timing and cost.
* A proxy whose interface drifts from the real service, so it is no longer a drop-in.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example structural_proxy
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
