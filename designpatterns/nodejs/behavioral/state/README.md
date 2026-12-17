# State (Node.js)

**What it is.** An object changes behaviour when its internal state changes,
by delegating to a state object. Here: an `Order` delegates `pay`, `ship`,
`deliver` and `cancel` to one of `NewState`, `PaidState`, `ShippedState`,
`DeliveredState`, `CancelledState`.

```
NEW --pay--> PAID --ship--> SHIPPED --deliver--> DELIVERED
 |            |
 +--cancel----+--cancel--> CANCELLED
```

**When to use it.** A lifecycle with rules per state, where a single
`switch (state)` in every method keeps growing.

## Trade-offs

- **Pro:** each state lists only the events it allows; everything else is
  rejected by the base class, so a forgotten case fails loudly.
- **Pro:** adding a state is adding a class.
- **Con:** more classes than a transition table; for simple machines a
  `Map` of `(state, event) → next` is fine (see the reference generator).

Invalid events throw `InvalidTransitionError` and leave the state unchanged
(match `fixtures/regression/state.json`). States hold no per-order data, so
one frozen shared instance per state is enough.

## API

| Member | Description |
|---|---|
| `new Order(id)` | starts in `NEW` |
| `order.state` | current state name |
| `order.apply(event)` / `pay()` / `ship()` / `deliver()` / `cancel()` | new state name |
| `order.history` | every state entered |
| `order.snapshot()` / `order.restore(token)` | memento used by undoable commands |
| `STATES` | the shared state objects |

## Usage

```js
const order = new Order('o1');
order.pay();   // 'PAID'
order.ship();  // 'SHIPPED'
order.cancel(); // throws InvalidTransitionError; still 'SHIPPED'
```

## Common mistakes

- Assigning the new state before the transition is known to be valid.
- Dispatching on a user-supplied event name without checking it
  (`order.apply('constructor')` must be rejected).
- Storing per-order data in shared state objects.

## How to run

`order-state.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node behavioral/state/order-state.js
```
