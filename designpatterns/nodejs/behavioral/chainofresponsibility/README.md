# Chain of Responsibility (Node.js)

**What it is.** A request travels along a chain of handlers until one of
them deals with it. An expense claim in cents goes to `TeamLead`, then
`Manager`, then `Director`; the first whose limit covers the amount approves
it. The client only knows the head of the chain.

Behaviour matches `fixtures/regression/chainofresponsibility.json`
(contract: `designpatterns/contracts/gof2.md`).

## How it works

| Role | Code |
|---|---|
| Handler | `Approver` (name, limit, private `#next`) |
| Concrete handlers | `TeamLead` (≤ 100000), `Manager` (≤ 500000), `Director` (≤ 2000000) |
| Result | `{ approvedBy, path }` |

- `approve(amountCents)` validates once (negative or non-integer →
  `InvalidAmountError`, a `RangeError`), then walks: each handler pushes its
  name onto `path`, approves if `amountCents <= limitCents`, otherwise
  forwards to its successor.
- The last handler with no successor returns `approvedBy: REJECTED`
  (`'rejected'`) with every handler in the path.
- `setNext` returns the successor, so `lead.setNext(m).setNext(d)` reads
  left to right. The walk itself (`#handle`) is a private method, so callers
  cannot skip the validation in `approve`.

## When to use it

- Several objects may handle a request and the right one is chosen at run
  time: approval levels, support tiers, middleware (Express and Koa are
  chains of responsibility), DOM event bubbling.
- Handlers should be added, removed or reordered without touching the sender.

## Trade-offs

| Pro | Con |
|---|---|
| The client calls one object and does not know the others | Nobody may handle the request; the end of the chain must say so |
| Handlers can be reordered or extended independently | The path is invisible unless recorded (here: `path`) |
| One rule per handler | Debugging means walking the chain |

If the rules are only data, an array of `[limit, name]` pairs and a loop is
simpler. The pattern pays off when handlers carry behaviour (the unit tests
override `canApprove` for one handler).

## API

| Member | Description |
|---|---|
| `new TeamLead()`, `new Manager()`, `new Director()` | concrete handlers |
| `setNext(handler)` | link a successor, returns it |
| `nextHandler()` | the successor or `null` |
| `canApprove(amountCents)` | `amountCents <= limitCents`; override per handler |
| `approve(amountCents)` | `{ approvedBy, path }`; `InvalidAmountError` for a negative amount |
| `defaultChain()` | `TeamLead → Manager → Director` |
| `REJECTED` | `'rejected'` |

## Usage

```js
import { defaultChain } from './approval-chain.js';

defaultChain().approve(250_000);
// { approvedBy: 'Manager', path: ['TeamLead', 'Manager'] }
```

## Common mistakes

- `<` instead of `<=`: a claim of exactly the limit is escalated.
- Returning `undefined` at the end of the chain instead of an explicit rejection.
- Validating in every handler, or in none.
- Building a cycle with `setNext`: a claim nobody approves then goes round until
  a `RangeError` (call stack exceeded).

## How to run

`approval-chain.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node behavioral/chainofresponsibility/approval-chain.js
```
