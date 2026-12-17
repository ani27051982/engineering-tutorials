# Adapter (Node.js)

**What it is.** A wrapper that converts one interface into the one a client
expects. Here: `FahrenheitToCelsiusAdapter` lets a `LegacyFahrenheitSensor`
(method `getTemperatureFahrenheit()`, field `serial`) be used as a
`TemperatureSensor` (`readCelsius()`, `id()`).

**When to use it.** Integrating third-party or legacy code you cannot or
should not change, behind the interface your application already uses.

## Trade-offs

- **Pro:** the client and the legacy class both stay unchanged.
- **Pro:** conversion logic lives in one tested place.
- **Con:** one more class per adapted type; deep mismatches (different error
  models, sync vs async) make adapters grow.

**Node.js notes.** JavaScript has no `interface` keyword. The contract is a
JSDoc `@typedef` plus a run-time duck-type check, `isTemperatureSensor()`.
The adapter uses composition (it *has* a legacy sensor), not inheritance.

## API

| Member | Description |
|---|---|
| `new LegacyFahrenheitSensor(serial, readHardware)` | adaptee |
| `new CelsiusSensor(id, readHardware)` | native implementation |
| `new FahrenheitToCelsiusAdapter(legacy)` | `readCelsius()`, `id()` |
| `fahrenheitToCelsius(f)` | `(f - 32) * 5 / 9` |
| `averageCelsius(sensors)` | client code; empty → `RangeError`, non-sensor → `TypeError` |

## Usage

```js
const legacy = new LegacyFahrenheitSensor('LEG-7', () => 86);
const sensors = [new CelsiusSensor('new-1', () => 20), new FahrenheitToCelsiusAdapter(legacy)];
averageCelsius(sensors); // 25
```

## Common mistakes

- Subclassing the legacy class and overriding methods: the "adapter" then
  exposes both interfaces and couples to the adaptee's internals.
- Converting once at construction time instead of on every read.
- Comparing converted floating-point values with `===` in tests.

## How to run

`temperature-adapter.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node structural/adapter/temperature-adapter.js
```
