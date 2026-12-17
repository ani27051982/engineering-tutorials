# Factory Method (Node.js)

**What it is.** A method that creates objects so callers name *what* they want
("email") rather than *which class* to instantiate. Here:
`NotificationFactory.create(channel)` returns an `EmailNotifier`,
`SmsNotifier` or `PushNotifier`, all subclasses of `Notifier`.

**When to use it.** The concrete type depends on run-time data (configuration,
user choice, a message field), or you want to add new types without editing
every call site.

## Trade-offs

- **Pro:** callers depend only on the `Notifier` interface; new channels are a
  `register()` call (open/closed principle).
- **Pro:** creation logic (validation, defaults) lives in one place.
- **Con:** one more indirection; for two fixed types a plain `if` is fine.
- **Con:** string keys fail at run time, not at compile time; hence the
  explicit `UnknownChannelError`.

## API

| Member | Description |
|---|---|
| `new NotificationFactory()` | pre-registered with `email`, `sms`, `push` |
| `create(channel)` | new notifier; case-insensitive; unknown → `UnknownChannelError` |
| `register(channel, creator)` | add or replace a channel |
| `channels()` | sorted channel names |
| `notifier.send(to, message)` | formatted line such as `[EMAIL] to=a@x.com body=Hi`; empty `to` → `TypeError` |

SMS bodies are cut at 160 characters, showing that each product can apply its
own rules behind the shared interface.

## Usage

```js
import { NotificationFactory } from './notification-factory.js';

const factory = new NotificationFactory();
factory.create('sms').send('+15550100', 'Your order shipped');
// '[SMS] to=+15550100 body=Your order shipped'
```

## Common mistakes

- Returning `undefined` for an unknown name instead of failing loudly.
- A `switch` in the factory *and* `instanceof` checks in callers: callers
  should only ever use the shared interface.
- Sharing one notifier instance when notifiers hold per-message state.

## How to run

`notification-factory.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node creational/factorymethod/notification-factory.js
```
