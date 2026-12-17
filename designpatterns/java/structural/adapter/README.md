# Adapter

Package `structural.adapter` · tests: `tests/unit/structural/adapter/`, plus the integration and regression suites.

## How to run

`FahrenheitSensorAdapter.java` has a `main` that runs this lesson on a small example and prints one line per step: a legacy Fahrenheit sensor is wrapped so that code written against `TemperatureSensor` reads Celsius; the adapter reads the legacy sensor live on every call, and a missing sensor is rejected.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=structural.adapter.FahrenheitSensorAdapter
# or without make:
mvn -q compile && java -cp target/classes structural.adapter.FahrenheitSensorAdapter
```

## Concept
Lets a class with an incompatible interface work where another interface is expected. `LegacyFahrenheitSensor` (vendor code, Fahrenheit, `getTemperatureFahrenheit()`) is wrapped by `FahrenheitSensorAdapter`, which implements our `TemperatureSensor` (`readCelsius()`).

## When to use it
- Integrating third-party or legacy code you cannot change.
- Isolating the rest of the code base from a vendor API so it can be swapped later.

## Trade-offs
| Pro | Con |
|---|---|
| Existing code and the legacy class both stay unchanged | One more class per adapted interface |
| Conversion logic lives in one place | Mismatched concepts (not just names) may not adapt cleanly |

This is an *object* adapter (composition). A *class* adapter would extend the legacy class, which fails here because it is `final` and couples the adapter to its internals.

## API
| Member | Meaning |
|---|---|
| `TemperatureSensor` | `double readCelsius()`, `String sensorId()` |
| `LegacyFahrenheitSensor(serial, fahrenheit)` | `getTemperatureFahrenheit()`, `getSerialNumber()`, `simulateReading(f)` |
| `FahrenheitSensorAdapter(LegacyFahrenheitSensor)` | null: `IllegalArgumentException` |
| `static double fahrenheitToCelsius(double)` | `(f - 32) * 5 / 9` |

## Usage
```java
TemperatureSensor sensor = new FahrenheitSensorAdapter(new LegacyFahrenheitSensor("SN-9", 98.6));
double celsius = sensor.readCelsius(); // 37.0
```

## Common mistakes
- Caching the converted value in the adapter: it then stops reflecting the live sensor.
- Integer division in the formula (`5 / 9 == 0` in Java).
- Letting the adapter grow business logic; it should only translate.
