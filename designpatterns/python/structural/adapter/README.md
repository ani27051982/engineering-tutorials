# Adapter

**Make an existing class fit an interface it was not written for.**
`FahrenheitToCelsiusAdapter` wraps a `LegacyFahrenheitSensor` (which only has
`get_temperature_f()`) and exposes the `TemperatureSensor` interface
(`read_celsius()`), converting units on the way.

## When to use

- You must use a class you cannot change (third-party, legacy, generated code)
  whose interface does not match what your code expects.
- You want new code to stay clean and unaware of the old interface.

## Trade-offs

- Pro: client code and legacy code both stay untouched.
- Pro: composition (the adapter *has* a legacy sensor), so it works with any
  object that offers `get_temperature_f()`.
- Con: one more class per mismatched interface; deep mismatches (different
  error models, sync vs async) make adapters complex.

`TemperatureSensor` is a `typing.Protocol` marked `@runtime_checkable`, so any
object with `read_celsius()` fits, and `isinstance` checks work.

## API

| Member | Meaning |
|---|---|
| `TemperatureSensor` | Protocol: `read_celsius() -> float` |
| `LegacyFahrenheitSensor(f)` | Adaptee: `get_temperature_f()`, `set_reading(f)` |
| `FahrenheitToCelsiusAdapter(legacy)` | Adapter: `read_celsius()` = `(F - 32) * 5 / 9` |
| `CelsiusSensor(c)` | A native sensor, for comparison |
| `average_celsius(sensors)` | Client code; empty list -> `ValueError` |

## Usage

```python
from structural.adapter import (
    CelsiusSensor, FahrenheitToCelsiusAdapter, LegacyFahrenheitSensor, average_celsius,
)

sensors = [CelsiusSensor(20.0), FahrenheitToCelsiusAdapter(LegacyFahrenheitSensor(86.0))]
assert average_celsius(sensors) == 25.0
```

## Common mistakes

- Caching the converted value in the adapter's constructor: the adapter then
  reports a stale reading forever. Convert on every call.
- Leaking the adaptee's quirks (units, error types) through the adapter.
- Subclassing the legacy class instead of wrapping it, which ties the adapter
  to one implementation and exposes all its old methods.

## How to run

The `main()` at the end of [temperature.py](temperature.py) is a runnable demo
(a legacy Fahrenheit sensor used, through the adapter, by Celsius-only client
code); run it from the language folder:

```bash
cd designpatterns/python
python3 -m structural.adapter.temperature
```
