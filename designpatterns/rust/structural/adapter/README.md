# Adapter (Rust)

**Concept.** Make an existing type usable through an interface it does not
implement. `LegacyFahrenheitSensor` (vendor code, Fahrenheit, numeric serial
number) is wrapped by `FahrenheitToCelsiusAdapter`, which implements the
`TemperatureSensor` trait the rest of the program uses (Celsius, string id).

**When to use.** Integrating third-party or legacy code you cannot change,
or isolating your code from an API you expect to replace.

## Trade-offs

* Pro: callers stay clean; the conversion lives in one small place.
* Con: one more type per foreign interface; an adapter can hide expensive or
  lossy conversions (unit rounding, error translation).
* Rust idiom: a wrapper struct (newtype) that implements the target trait.
  The orphan rule forbids implementing your trait for a foreign type only
  when *both* are foreign, so for a local trait you could implement it
  directly; the wrapper still keeps the conversion explicit.

## API

| Item | Meaning |
|---|---|
| `trait TemperatureSensor { sensor_id(), read_celsius() }` | target interface |
| `LegacyFahrenheitSensor::{new, get_temperature_f, serial_number}` | adaptee |
| `FahrenheitToCelsiusAdapter::{new, into_inner}` | adapter |
| `CelsiusSensor` | a native implementation |
| `fahrenheit_to_celsius(f)`, `average_celsius(&[&dyn TemperatureSensor])` | helpers |

## Usage

```rust
use designpatterns::structural::adapter::*;

let legacy = FahrenheitToCelsiusAdapter::new(LegacyFahrenheitSensor::new(7, 212.0));
let modern = CelsiusSensor::new("lab", 20.0);
let avg = average_celsius(&[&legacy, &modern]).unwrap(); // 60.0
```

## Common mistakes

* Converting in the wrong order: `f - 32 * 5 / 9` instead of `(f - 32) * 5 / 9`.
* Comparing floats with `==` in tests; compare with a small tolerance.
* Letting legacy types leak past the adapter into the rest of the code.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example structural_adapter
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
