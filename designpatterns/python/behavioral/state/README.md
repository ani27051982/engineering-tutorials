# State

**An object changes its behaviour when its internal state changes, by delegating to a state object.**
An `Order` moves through its lifecycle; each stage is a class that accepts only
the events legal for it.

```text
NEW --pay--> PAID --ship--> SHIPPED --deliver--> DELIVERED
 |            |
 +--cancel----+--> CANCELLED
```

Behaviour matches `fixtures/regression/state.json`.

## How it works

- `OrderState` (base) rejects every event with `InvalidTransitionError`.
- `NewState`, `PaidState`, `ShippedState` override only their legal events and
  return the next state. `DeliveredState` and `CancelledState` are terminal.
- `Order.handle(event)` calls the method of the current state and stores the
  result. It never inspects the state's name: no big `if/elif` chain.
- States hold no per-order data, so one shared instance of each is enough.

## When to use

- Behaviour depends heavily on a mode, and conditionals on that mode are
  spreading through many methods.
- Transitions have rules worth making explicit and testable.

## Trade-offs

- Pro: each state's rules are in one small class; illegal transitions are
  impossible by construction.
- Con: more classes than a transition table. For pure "state + event -> next
  state" logic a dict `{(state, event): next}` is a valid, simpler choice; the
  State pattern pays off when states also differ in other behaviour.

## API

| Member | Meaning |
|---|---|
| `Order(order_id="order")` | Starts in `NEW`; `state` (name), `history` (names) |
| `Order.handle(event)` | `pay`, `ship`, `deliver`, `cancel`; returns the new state name |
| `Order.pay()` ... `Order.cancel()` | Shortcuts |
| `Order.restore(name)` | Memento-style jump used by undo commands (bypasses the rules on purpose) |
| `InvalidTransitionError` | Raised for illegal or unknown events; state is unchanged |

## Usage

```python
from behavioral.state import InvalidTransitionError, Order

order = Order()
order.pay()
try:
    order.deliver()
except InvalidTransitionError:
    pass
assert order.state == "PAID"
```

## Common mistakes

- Changing the state before validating the event, leaving a half-applied
  transition when it fails.
- Letting terminal states accept events ("pay a delivered order").
- Re-introducing a `switch` on the state name in the context, which defeats
  the pattern.

## How to run

The `main()` at the end of [order_state.py](order_state.py) is a runnable demo
(walk an order through its lifecycle and try transitions that are not allowed);
run it from the language folder:

```bash
cd designpatterns/python
python3 -m behavioral.state.order_state
```
