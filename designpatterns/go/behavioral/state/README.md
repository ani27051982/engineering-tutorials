# State (Go)

**What it is.** An object whose behaviour depends on its state, with one type
per state. `Order` (the context) delegates each event (`pay`, `ship`,
`deliver`, `cancel`) to its current state object, which returns the next
state or an error.

```
NEW --pay--> PAID --ship--> SHIPPED --deliver--> DELIVERED
 |            |
 +--cancel----+--cancel--> CANCELLED
```

**When to use it.** Lifecycles with several states and rules that differ per
state (orders, documents, connections). If the table is tiny, a `switch` is
fine; the pattern pays off when states gain their own data and behaviour.

## Behaviour (matches `fixtures/regression/state.json`)

An event the current state does not accept returns a `*TransitionError`
(`errors.Is(err, ErrInvalidTransition)`) and leaves the state unchanged.
`DELIVERED` and `CANCELLED` accept nothing.

## Go-specific design

States embed `refuseAll`, which rejects every event, and override only the
events they accept. Embedding gives Go "default methods". State methods are
unexported, so only `Order` can drive transitions. `Save`/`Restore` expose an
opaque `Memento` for undo without allowing arbitrary state changes.

## API

```go
func NewOrder(id string) *Order
func (o *Order) Status() Status            // NEW, PAID, SHIPPED, DELIVERED, CANCELLED
func (o *Order) Pay() / Ship() / Deliver() / Cancel() error
func (o *Order) Apply(event string) error  // by name; ErrUnknownEvent
func (o *Order) Save() Memento
func (o *Order) Restore(m Memento) error   // ErrInvalidMemento for the zero value
```

## Usage

```go
o := state.NewOrder("o-1")
_ = o.Pay()
if err := o.Deliver(); errors.Is(err, state.ErrInvalidTransition) {
    // still PAID: must ship first
}
```

## Common mistakes

* Changing state before checking the transition is valid (error leaves a
  half-moved object).
* One giant `switch state { case ...: switch event {...} }` that every new
  state must edit.
* Exporting a `SetStatus` that bypasses the rules.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./behavioral/state/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
