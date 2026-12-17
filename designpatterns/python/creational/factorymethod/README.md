# Factory Method

**Create objects through a method that decides which class to instantiate.**
Callers ask `NotificationFactory().create("sms")` and get something that
behaves like a `Notifier`; they never name `SmsNotifier`.

## When to use

- The concrete class depends on run-time data (a channel name from config,
  a user preference).
- You want to add new variants without editing every caller.

## Trade-offs

- Pro: callers depend only on the `Notifier` interface; new channels are added
  with `register()` (open/closed principle).
- Pro: construction rules (normalising the name, errors for unknown channels)
  live in one place.
- Con: one more indirection; for two fixed classes a plain `if` may be clearer.

This tutorial shows the *parameterised* factory method (one `create(name)`
method backed by a registry). The classic GoF variant instead overrides a
`create_notifier()` method in subclasses of a "creator" class; the idea, letting
a method rather than the caller choose the class, is the same.
`Notifier.send()` is also a small *template method*: shared validation, with
per-channel formatting in `_format()`.

## API

| Member | Meaning |
|---|---|
| `NotificationFactory.create(channel)` | New notifier for `email`, `sms`, `push` (case-insensitive); unknown -> `UnknownChannelError` (a `ValueError`) |
| `register(channel, creator)` | Add or replace a channel |
| `channels()` | Registered names, sorted |
| `Notifier.send(to, message)` | Returns a receipt such as `EMAIL to ann@example.com: Hi`; blank `to` -> `ValueError` |

SMS receipts cut the message to 160 characters.

## Usage

```python
from creational.factorymethod import NotificationFactory

notifier = NotificationFactory().create("push")
assert notifier.send("device-7", "Your order shipped") == "PUSH to device-7: Your order shipped"
```

## Common mistakes

- Registering instances instead of creators: every caller would then share
  (and possibly mutate) the same notifier.
- Normalising names in `create` but not in `register` (or the reverse), so
  `"Email"` registered is never found as `"email"`.
- Returning `None` for an unknown channel: the error surfaces far away, as an
  `AttributeError` on `None.send`. Fail fast with a clear exception.

## How to run

The `main()` at the end of [notification_factory.py](notification_factory.py)
is a runnable demo (create notifiers by channel name, register a new channel,
and the error paths); run it from the language folder:

```bash
cd designpatterns/python
python3 -m creational.factorymethod.notification_factory
```
