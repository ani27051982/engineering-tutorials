//! Runnable demo of the Adapter lesson: a legacy Fahrenheit sensor is
//! wrapped so it fits the `TemperatureSensor` interface the rest of the code uses.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example structural_adapter
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::structural::adapter::{
    average_celsius, fahrenheit_to_celsius, CelsiusSensor, FahrenheitToCelsiusAdapter,
    LegacyFahrenheitSensor, TemperatureSensor,
};

/// Reads a modern sensor and an adapted legacy one through the same trait,
/// averages them, and shows the empty-input edge case.
fn main() {
    println!("== Adapter (FahrenheitToCelsiusAdapter) ==");

    let legacy = LegacyFahrenheitSensor::new(7, 212.0);
    println!(
        "legacy.get_temperature_f() -> {} (serial {})",
        legacy.get_temperature_f(),
        legacy.serial_number()
    );
    println!(
        "fahrenheit_to_celsius(98.6) -> {:.1}",
        fahrenheit_to_celsius(98.6)
    );

    // The adapter owns the legacy object and translates on every read, so
    // the legacy class itself never changes.
    let adapted = FahrenheitToCelsiusAdapter::new(legacy);
    let modern = CelsiusSensor::new("lab", 20.0);
    for sensor in [&adapted as &dyn TemperatureSensor, &modern] {
        println!(
            "sensor {:?}.read_celsius() -> {:.1}",
            sensor.sensor_id(),
            sensor.read_celsius()
        );
    }

    println!(
        "average_celsius([adapted, modern]) -> {:?}",
        average_celsius(&[&adapted, &modern])
    );
    // Edge case: no sensors means no average (None), not a division by zero.
    println!("average_celsius([]) -> {:?}", average_celsius(&[]));

    // The original object can be taken back out of the adapter.
    let back = adapted.into_inner();
    println!("into_inner().serial_number() -> {}", back.serial_number());
}
