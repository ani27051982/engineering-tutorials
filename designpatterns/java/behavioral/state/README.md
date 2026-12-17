# State

Package `behavioral.state` · tests: `tests/unit/behavioral/state/`, plus the integration and regression suites.

## How to run

`Order.java` has a `main` that runs this lesson on a small example and prints one line per step: an order moves NEW -> PAID -> SHIPPED -> DELIVERED, each state object deciding which events it accepts; a forbidden event throws and leaves the order where it was; events can also be dispatched by name.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=behavioral.state.Order
# or without make:
mvn -q compile && java -cp target/classes behavioral.state.Order
```

## Concept
An object changes its behaviour when its internal state changes, by delegating to one object per state. The order lifecycle `NEW -> PAID -> SHIPPED -> DELIVERED`, with `cancel` allowed from NEW and PAID, matches `state.json`. Invalid events throw `InvalidTransitionException` and leave the state unchanged.

## When to use it
- Behaviour depends on a status field and the rules per status keep growing.
- Workflows with clear states and transitions (orders, documents, connections).

## Trade-offs
| Pro | Con |
|---|---|
| Each state's rules in one class; adding a state does not touch the others | More classes than a `switch` |
| Invalid transitions rejected by default (interface defaults throw) | Transitions are spread across classes; draw the diagram in docs |
| States are stateless singletons: no allocation per transition | |

`OrderState` is a `sealed` interface, so the compiler knows the full list of states. `Order.handle(String)` only maps event names to methods; whether the event is allowed is decided by the state classes, not by a big `switch`.

## API
| Member | Meaning |
|---|---|
| `Order(id)` | starts in NEW |
| `pay()`, `ship()`, `deliver()`, `cancel()` | return the new `OrderStatus` or throw `InvalidTransitionException` |
| `handle(String event)` | dispatch by name; unknown name: `IllegalArgumentException` |
| `status()` | current `OrderStatus` |
| `restore(OrderStatus)` | memento restore for undo (used by the command integration test) |
| `OrderState` | `NewState`, `PaidState`, `ShippedState`, `DeliveredState`, `CancelledState` |

## Usage
```java
Order order = new Order("o1");
order.pay();      // PAID
order.ship();     // SHIPPED
order.cancel();   // throws InvalidTransitionException, still SHIPPED
```

## Common mistakes
- Assigning the new state before validating, so a failed event still changes the state.
- Re-introducing a `switch (status)` in every method of the context.
- Storing per-order data in the shared state singletons.
