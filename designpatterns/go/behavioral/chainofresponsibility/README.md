# Chain of Responsibility (Go)

**What it is.** A request travels along a chain of handlers until one of
them deals with it. An expense claim in cents goes to `TeamLead`, then
`Manager`, then `Director`; the first whose limit covers the amount approves
it. The caller only holds the head of the chain.

Behaviour matches `fixtures/regression/chainofresponsibility.json`
(contract: `designpatterns/contracts/gof2.md`).

## How it works

* `Approver` is the handler interface: `Name`, `LimitCents`, `CanApprove`,
  `SetNext`, `NextHandler`. The concrete types `TeamLead`, `Manager` and
  `Director` embed a small `link` struct that provides them.
* `Approve(start, amount)` validates once (`ErrNegativeAmount`), then walks:
  each handler adds its name to `Path`, approves if `amount <= LimitCents()`,
  otherwise the claim moves to `NextHandler()`. Past the last handler the
  result is `Rejected` (`"rejected"`) with the full path.
* `SetNext` returns the successor, so `lead.SetNext(m).SetNext(d)` reads left
  to right.
* **Go note.** Embedding is not inheritance: a method on the embedded `link`
  cannot call an override defined on the outer type. That is why the walk is
  a function over the `Approver` interface instead of a method on `link`; a
  type that overrides `CanApprove` (see the unit tests) is honoured.

## When to use it

* Several objects may handle a request and the right one is chosen at run
  time: approval levels, support tiers, `net/http` middleware chains.
* Handlers should be added, removed or reordered without touching the caller.

## Trade-offs

* Pro: the caller depends on one interface; handlers stay independent and
  hold one rule each.
* Con: nobody may handle the request, so the end of the chain must say so
  explicitly; the path is invisible unless recorded (here: `Path`).
* If the rules are only data, a slice of `{limit, name}` and a loop is
  simpler. The pattern pays off when handlers carry behaviour of their own.

## API

```go
type Approver interface {
    Name() string
    LimitCents() int64
    CanApprove(amountCents int64) bool
    SetNext(next Approver) Approver
    NextHandler() Approver
}
type Result struct{ ApprovedBy string; Path []string }  // Approved() bool
const Rejected = "rejected"
var ErrNegativeAmount error
func NewTeamLead() *TeamLead   // 100000
func NewManager() *Manager     // 500000
func NewDirector() *Director   // 2000000
func DefaultChain() Approver   // TeamLead -> Manager -> Director
func Approve(start Approver, amountCents int64) (Result, error)
```

## Usage

```go
res, err := chainofresponsibility.Approve(chainofresponsibility.DefaultChain(), 250_000)
// res.ApprovedBy == "Manager", res.Path == []string{"TeamLead", "Manager"}
```

## Common mistakes

* `<` instead of `<=`: a claim of exactly the limit is escalated.
* Putting the walk in a method of the embedded struct, which silently ignores
  overrides on the outer type.
* Returning a zero `Result` at the end of the chain instead of `Rejected`
  with the path.
* Building a cycle with `SetNext`, so the walk never ends.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./behavioral/chainofresponsibility/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
