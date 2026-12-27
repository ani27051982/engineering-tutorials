# Chain of Responsibility

Package `behavioral.chainofresponsibility` · tests: `tests/unit/behavioral/chainofresponsibility/`, plus the integration and regression suites.

## How to run

`Approver.java` has a `main` that runs this lesson on a small example and prints one line per step: expenses walk the chain TeamLead -> Manager -> Director until a handler can approve them, and the result records the path walked. Also shows an amount nobody may approve, a custom chain, and a negative amount.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=behavioral.chainofresponsibility.Approver
# or without make:
mvn -q compile && java -cp target/classes behavioral.chainofresponsibility.Approver
```

## Concept
Passes a request along a chain of handlers until one of them deals with it. An expense claim in cents goes to `TeamLead`, then `Manager`, then `Director`; the first handler whose limit covers the amount approves it, and each handler knows only its successor. The client holds the head of the chain and nothing else. Behaviour matches `chainofresponsibility.json` (contract: `designpatterns/contracts/gof2.md`).

| Role | Class |
|---|---|
| Handler (approve or pass on) | `Approver` (abstract) |
| Concrete handlers | `TeamLead` (≤ 100000), `Manager` (≤ 500000), `Director` (≤ 2000000) |
| Result | `ApprovalResult(approvedBy, path)` |

`approve(amount)` validates once (negative → `IllegalArgumentException`), then walks: each handler appends its name to the path and approves if `amount <= limitCents()` (inclusive), otherwise forwards. When the last handler cannot approve, the result is `approvedBy == ApprovalResult.REJECTED` (`"rejected"`) with every handler in the path. Each handler forwards by calling its successor, so the walk is one stack frame per handler; that is fine for a handful of approval levels.

## When to use it
- Several objects may handle a request and the right one is decided at run time: approval levels, support tiers, servlet filters, UI event bubbling.
- You want to add, remove or reorder handlers without touching the sender.

## Trade-offs
| Pro | Con |
|---|---|
| Sender and receivers are decoupled; the client calls one object | Nobody is guaranteed to handle the request; you need an explicit "rejected" end |
| Handlers can be reordered or added without changing the others | The path is hidden unless you record it (here: `path`) |
| Each handler holds one rule | Long chains cost a call per handler, and debugging means walking the chain |

A plain list of `(limit, name)` pairs and a loop is simpler when the rules are only data. The pattern pays off when handlers carry behaviour of their own (the unit tests override `canApprove` in one handler).

## API
| Member | Meaning |
|---|---|
| `Approver.name()`, `limitCents()` | set by each concrete handler's constructor |
| `setNext(handler)` | links a successor and returns it, so `a.setNext(b).setNext(c)` builds a → b → c |
| `nextHandler()` | the successor, `null` at the end |
| `canApprove(amount)` | `amount <= limitCents()`; override to change one handler's rule |
| `approve(amount)` | starts the walk at this handler; negative → `IllegalArgumentException` |
| `ApprovalResult` | record `approvedBy`, `path` (unmodifiable), `approved()` |
| `Approver.defaultChain()` | `TeamLead → Manager → Director`, returns the head |

## Usage
```java
ApprovalResult result = Approver.defaultChain().approve(250_000); // 2,500.00
result.approvedBy(); // "Manager"
result.path();       // [TeamLead, Manager]
```

## Common mistakes
- Using `<` instead of `<=`: a claim of exactly the limit is escalated.
- Forgetting the end of the chain: the last handler must reject explicitly instead of returning `null`.
- Validating in every handler (or in none): validate once at the entry point.
- Building a cycle with `setNext`; a claim nobody approves then goes round until a `StackOverflowError`.
