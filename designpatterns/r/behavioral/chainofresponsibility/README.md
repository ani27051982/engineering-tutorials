# Chain of Responsibility (R)

**What it is.** A request travels along a chain of handlers until one of them deals with
it. An expense claim in cents goes to `TeamLead`, then `Manager`, then `Director`; the first
handler whose limit covers the amount approves it. Each handler knows only its successor,
and the client holds only the head of the chain.

**When to use it.** Several objects may handle a request and the right one is decided at
run time: approval levels, support tiers, middleware, event bubbling. Also when handlers
should be added or reordered without touching the sender.

## Trade-offs

| Pros | Cons |
|---|---|
| Sender and handlers are decoupled; the client calls one object | Nobody is guaranteed to handle the request: the end of the chain must reject explicitly |
| Handlers can be reordered or replaced alone | The path is invisible unless recorded (here: `path`) |
| Each handler holds one rule; override `can_approve()` to change one | A list of limits and a loop is simpler when rules are only data |

## Rules (match `fixtures/regression/chainofresponsibility.json`)

* Limits are 100000, 500000 and 2000000 cents and **inclusive**.
* Each handler appends its name to `path` before deciding, so a rejection shows who looked.
* When nobody approves, `approved_by` is `REJECTED` (`"rejected"`) and `path` lists every handler.
* A negative (or non-whole) amount raises `invalid_amount_error` before any handler looks;
  zero is valid. Contract: `designpatterns/contracts/gof2.md`.

## API

| Name | Purpose |
|---|---|
| `Approver`: fields `name`, `limit_cents`; `set_next(h)` returns `h`, `next_handler()`, `can_approve(amount)`, `approve(amount)` | Handler base class |
| `TeamLead$new()`, `Manager$new()`, `Director$new()` | Concrete handlers |
| `ApprovalResult(approved_by, path)` | Result list: `approved_by`, `path`, `approved` |
| `default_chain()` | `TeamLead -> Manager -> Director`, returns the head |
| `REJECTED` | `"rejected"` |

## Usage

```r
r <- default_chain()$approve(250000)   # 2,500.00
r$approved_by                          # "Manager"
r$path                                 # c("TeamLead", "Manager")

lead <- TeamLead$new()
lead$set_next(Manager$new())$set_next(Director$new())
lead$approve(3000000)$approved_by      # "rejected"
```

## Common mistakes

* Using `<` instead of `<=`: a claim of exactly the limit is escalated.
* Returning `NULL` at the end of the chain instead of an explicit rejection.
* Validating in every handler (or in none) instead of once at the entry point.
* Building a cycle with `set_next`; the walk then never ends.

## How to run

`chainofresponsibility.R` ends with a demo that exercises this lesson and prints each
step; it sits in an `if (sys.nframe() == 0L)` block, so it runs only when the file is
executed as a script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript behavioral/chainofresponsibility/chainofresponsibility.R
```
