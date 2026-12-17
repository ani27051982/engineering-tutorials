# State (R)

**What it is.** An object (`Order`) delegates behaviour to a state object that it swaps as
it changes state. Each state class (`NewState`, `PaidState`, `ShippedState`,
`DeliveredState`, `CancelledState`) overrides only the events it allows and returns the
next state; everything else falls through to `OrderState`, which rejects the event.

```
NEW --pay--> PAID --ship--> SHIPPED --deliver--> DELIVERED
 |            |
 +--cancel----+--cancel--> CANCELLED
```

**When to use it.** Behaviour depends on a lifecycle with clear states and transitions,
and the `switch(state, ...)` blocks are starting to repeat across methods.

## Trade-offs

| Pros | Cons |
|---|---|
| Each state's rules in one small class | More classes than a transition table |
| Adding a state does not touch the others | The full diagram is spread over several classes |
| Invalid transitions are impossible by construction | |

Invariant: an invalid event raises `invalid_transition_error` (fields `event`, `state`)
and the state is unchanged, because `Order$handle()` assigns the new state only after the
state object returned successfully.

## API

| Method | Purpose |
|---|---|
| `Order$new(id)` | Starts in `NEW` |
| `$handle(event)` / `$pay()`, `$ship()`, `$deliver()`, `$cancel()` | Apply an event; returns the new state name |
| `$state()`, `$history()` | Current state, states visited |
| `$restore(state_name)` | Memento hook for undo (used by the Command integration test) |
| `OrderState` subclasses | One per state; `is_terminal()` |

## Usage

```r
o <- Order$new()
o$pay(); o$ship()
tryCatch(o$cancel(), invalid_transition_error = function(e) conditionMessage(e))
o$state()   # "SHIPPED"
```

## Common mistakes

* One big `switch` on a state string in every method (what this pattern replaces).
* Changing the state before validating the event, leaving it half-changed on error.
* Letting `restore()` become a back door around business rules.

## How to run

`state.R` ends with a demo that exercises this lesson and prints each step; it sits in
an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript behavioral/state/state.R
```
