# Factory Method

Package `creational.factorymethod` · tests: `tests/unit/creational/factorymethod/`, plus the integration and regression suites.

## Concept
Callers ask a factory for "a notifier for channel X" and receive an object that implements `Notifier`, without naming (or importing) the concrete class. `NotificationFactory.create("email")` returns an `EmailNotifier`, `"sms"` an `SmsNotifier`, `"push"` a `PushNotifier`.

## When to use it
- The concrete type is chosen at run time (from configuration, user input, a message header).
- You want to add new variants without touching the callers (open/closed principle).
- Construction is non-trivial and should live in one place.

## Trade-offs
| Pro | Con |
|---|---|
| Callers depend on the interface only | One more indirection to read through |
| New channels are one `register(...)` call | String keys move type errors to run time (unknown channel throws) |
| Each `create` returns a fresh object, so notifiers may hold state | |

The classic GoF form makes `create` an abstract method overridden by subclasses. This lesson uses the common modern variant: a table of constructor references (`Supplier<Notifier>`), which gives the same decoupling without a class per product.

## API
| Member | Meaning |
|---|---|
| `Notifier` | `channel()`, `send(to, message)` returning the formatted delivery line |
| `NotificationFactory()` | registers `email`, `sms`, `push` |
| `Notifier create(String channel)` | case-insensitive, trimmed; unknown or blank: `IllegalArgumentException` |
| `void register(String channel, Supplier<Notifier>)` | add a channel |
| `List<String> channels()` | registered names in order |

Formats: `[EMAIL] to <to>: <msg>`, `[SMS] to <to>: <msg>` (cut to 160 characters), `[PUSH] to <to>: <msg>`.

## Usage
```java
Notifier notifier = new NotificationFactory().create(userPreference); // "email", "sms" or "push"
String line = notifier.send("ann@example.com", "Your order shipped");
```

## Common mistakes
- Returning `null` for an unknown channel: the failure surfaces far away as a `NullPointerException`. Throw at the factory.
- Caching and sharing one instance when products hold per-use state.
- A giant `switch` that must be edited for every new product instead of a registration table.
