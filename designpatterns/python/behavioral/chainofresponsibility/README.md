# Chain of Responsibility

**Pass a request along a chain of handlers until one of them deals with it.**
An expense claim (in cents) goes to `TeamLead`, then `Manager`, then
`Director`; the first one whose limit covers the amount approves it. The
client only knows the head of the chain.

Behaviour matches `fixtures/regression/chainofresponsibility.json`
(contract: `designpatterns/contracts/gof2.md`).

## How it works

| Role | Class |
|---|---|
| Handler (approve or pass on) | `Approver` |
| Concrete handlers | `TeamLead` (≤ 100000), `Manager` (≤ 500000), `Director` (≤ 2000000) |
| Result | `ApprovalResult(approved_by, path)` |

- `approve(amount)` validates once (negative → `InvalidAmountError`), then
  walks: each handler appends its name to the path, approves if
  `amount <= limit_cents` (inclusive), otherwise forwards to `next_handler()`.
- The last handler with no successor returns `approved_by == REJECTED`
  (`"rejected"`), with every handler in the path.
- Each handler knows only its successor. `set_next` returns the successor, so
  `lead.set_next(Manager()).set_next(Director())` reads left to right.

## When to use it

- Several objects may handle a request and the right one is decided at run
  time: approval levels, support tiers, middleware, event bubbling in a UI.
- You want to add, remove or reorder handlers without touching the sender.

## Trade-offs

| Pro | Con |
|---|---|
| Sender and receivers are decoupled; the client calls one object | No guarantee anyone handles the request; you need an explicit "rejected" end |
| Handlers can be reordered or added without changing the others | The path is hidden unless you record it (here: `path`) |
| Each handler holds one rule (single responsibility) | Long chains cost a call per handler; debugging means walking the chain |

A plain list of `(limit, name)` pairs and a loop is simpler when the rules
are only data. The pattern pays off when handlers carry behaviour of their
own (the unit tests override `can_approve` for one handler).

## API

| Member | Meaning |
|---|---|
| `Approver.name`, `.limit_cents` | class attributes set by each concrete handler |
| `set_next(handler) -> handler` | link a successor, returns it for chaining |
| `next_handler() -> Approver \| None` | the successor |
| `can_approve(amount) -> bool` | `amount <= limit_cents`; override to change one handler's rule |
| `approve(amount) -> ApprovalResult` | start the walk here; negative → `InvalidAmountError` (a `ValueError`) |
| `ApprovalResult` | `approved_by: str`, `path: tuple[str, ...]`, `approved: bool` |
| `default_chain()` | `TeamLead -> Manager -> Director` |

## Usage

```python
from behavioral.chainofresponsibility import default_chain

result = default_chain().approve(250_000)  # 2,500.00
assert result.approved_by == "Manager"
assert result.path == ("TeamLead", "Manager")
```

## Common mistakes

- Using `<` instead of `<=`: a claim of exactly the limit is escalated.
- Forgetting the end of the chain: the last handler must reject explicitly
  instead of returning `None` or raising an unrelated error.
- Validating in every handler (or in none): validate once at the entry point.
- Building a cycle with `set_next`; a claim nobody approves then goes round until
  a `RecursionError`.

## How to run

The `main()` at the end of [approval.py](approval.py) is a runnable demo
(claims of different sizes walk TeamLead -> Manager -> Director); run it from
the language folder:

```bash
cd designpatterns/python
python3 -m behavioral.chainofresponsibility.approval
```
