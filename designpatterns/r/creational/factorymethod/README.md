# Factory Method (R)

**What it is.** Callers ask a factory for "a notifier for channel X" and receive an
object with a common interface (`send(to, message)`), without naming the concrete
class. `NotificationFactory$create("sms")` returns an `SmsNotifier`.

**When to use it.** The concrete type depends on run-time data (config, user choice,
message type) and you want a single place that maps names to constructors, so adding a
channel does not mean editing every `if/else` in the code base.

## Trade-offs

| Pros | Cons |
|---|---|
| Callers depend on the `Notifier` interface only | One more indirection to read |
| New products via `register()`, no edits to callers (Open/Closed) | A typo in a channel name is a run-time error, not a compile error |
| Shared validation lives in the base class `send()` | |

## API

| Function / method | Purpose |
|---|---|
| `NotificationFactory$new()` | Factory with `email`, `sms`, `push` |
| `factory$create(channel)` | New notifier; unknown → `unknown_channel_error` |
| `factory$register(channel, constructor)` | Add or replace a channel |
| `factory$channels()` | Sorted channel names |
| `notifier$send(to, message)` | Formatted string, e.g. `"[EMAIL] to=a@b.c: Hi"`; empty `to` → `invalid_recipient_error` |

Formats: `[EMAIL] to=<to>: <msg>`, `[SMS] to=<to>: <msg>` (body cut to 160 chars),
`[PUSH] to=<to>: <msg>`.

## Usage

```r
factory <- NotificationFactory$new()
factory$create("email")$send("alice@example.com", "Your order shipped")
#> "[EMAIL] to=alice@example.com: Your order shipped"
```

## Common mistakes

* Returning `NULL` for an unknown channel: the error then appears far away as
  "attempt to apply non-function". Fail at the factory with a clear message.
* Putting the `switch()` in every caller instead of in one factory.
* Registering an *instance* instead of a constructor, so every caller shares one object.

## How to run

`factorymethod.R` ends with a demo that exercises this lesson and prints each step; it
sits in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as
a script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript creational/factorymethod/factorymethod.R
```
