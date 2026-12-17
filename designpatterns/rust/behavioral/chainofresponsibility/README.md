# Chain of Responsibility (Rust)

**Concept.** Pass a request along a chain of handlers until one of them deals
with it. An expense claim in cents goes to `TeamLead`, then `Manager`, then
`Director`; the first handler whose limit covers the amount approves it. Each
handler knows only its successor, and the client holds only the head.

Rules (`fixtures/regression/chainofresponsibility.json`, contract in
`designpatterns/contracts/gof2.md`): limits are 100000, 500000 and 2000000
cents and **inclusive**; each handler adds its name to `path` before
deciding; when the last handler cannot approve, `approved_by` is `REJECTED`
(`"rejected"`) and `path` lists every handler; a negative amount is
`Err(ApprovalError::NegativeAmount)` before any handler looks at it (zero is
fine).

**When to use.** Several objects may handle a request and the right one is
decided at run time: approval levels, support tiers, middleware stacks, event
bubbling. Also when handlers should be added or reordered without touching
the sender.

## Trade-offs

* Pro: sender and handlers are decoupled; each handler holds one rule and can
  be replaced or reordered alone.
* Con: nobody is guaranteed to handle the request, so the end of the chain
  must reject explicitly; the path is invisible unless recorded (`path`).
* A list of `(name, limit)` pairs and a loop is simpler when the rules are
  only data. The pattern pays off when handlers carry behaviour (the unit
  tests override `can_approve` in one handler).
* Rust: a handler **owns** its successor (`Option<Box<dyn Approver>>`), so a
  chain is built inside-out with `with_next`, and a cycle cannot be built at
  all. The walk lives in the trait's provided methods, so a custom handler
  only supplies `name`, `limit_cents` and `successor`.

## API

| Item | Meaning |
|---|---|
| `trait Approver { name, limit_cents, successor, can_approve, approve, handle }` | handler interface; `approve(amount) -> Result<ApprovalResult, ApprovalError>` starts the walk at that handler |
| `TeamLead`, `Manager`, `Director` | `new()`, `with_next(next) -> Self`, `LIMIT_CENTS` |
| `ApprovalResult { approved_by, path }` | `approved()` is false for `REJECTED` |
| `ApprovalError::NegativeAmount(i64)` | negative claim |
| `default_chain() -> Box<dyn Approver>` | `TeamLead -> Manager -> Director` |

## Usage

```rust
use designpatterns::behavioral::chainofresponsibility::{default_chain, Approver, Director, Manager, TeamLead};

let r = default_chain().approve(250_000).unwrap(); // 2,500.00
assert_eq!(r.approved_by, "Manager");
assert_eq!(r.path, ["TeamLead", "Manager"]);

// Building by hand: inside-out, because each handler owns the next one.
let chain = TeamLead::new().with_next(Manager::new().with_next(Director::new()));
assert!(!chain.approve(3_000_000).unwrap().approved());
```

## Common mistakes

* `amount < limit` instead of `<=`: a claim of exactly the limit is escalated.
* Returning nothing at the end of the chain instead of an explicit rejection.
* Validating in every handler (or in none) instead of once at the entry point.
* Recording the handler's name only when it approves, so a rejection hides who looked.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example behavioral_chainofresponsibility
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
