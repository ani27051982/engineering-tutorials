# Adapter (R)

**What it is.** A wrapper that makes an existing class fit an interface it does not
implement. `FahrenheitSensorAdapter` wraps a `LegacyFahrenheitSensor` (which only has
`read_fahrenheit()`) and exposes the `TemperatureSensor` interface (`read_celsius()`).

**When to use it.** You must use code you cannot or should not change (a vendor SDK, a
legacy module) from code written against your own interface.

## Trade-offs

| Pros | Cons |
|---|---|
| Neither side changes | One more class per mismatched API |
| Conversion logic lives in one place | Can hide costly conversions behind a cheap-looking call |
| Client code stays uniform (`average_celsius()`) | |

This is an *object adapter* (composition). It keeps a reference to the legacy sensor and
converts on every read, so it never returns a stale value.

## API

| Name | Purpose |
|---|---|
| `TemperatureSensor` | Target interface: `read_celsius()`, `sensor_id()` |
| `CelsiusSensor$new(id, celsius)` | Native implementation |
| `LegacyFahrenheitSensor$new(serial, f)` | Adaptee: `read_fahrenheit()`, `get_serial()`, `update(f)` |
| `FahrenheitSensorAdapter$new(legacy)` | The adapter |
| `fahrenheit_to_celsius(f)` | `(f - 32) * 5 / 9` |
| `average_celsius(sensors)` | Client code that only knows `TemperatureSensor` |

## Usage

```r
roof <- FahrenheitSensorAdapter$new(LegacyFahrenheitSensor$new("R-9", 50))
average_celsius(list(CelsiusSensor$new("lab", 20), roof))  # 15
```

## Common mistakes

* Copying the reading at construction time (the adapter goes stale).
* Editing the legacy class instead of adapting it (breaks its other users).
* Letting the adapter grow business logic: it should only translate.

## How to run

`adapter.R` ends with a demo that exercises this lesson and prints each step; it sits in
an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript structural/adapter/adapter.R
```
