//! # Adapter
//!
//! New code expects a [`TemperatureSensor`] that reports **Celsius**. An old
//! vendor library ([`LegacyFahrenheitSensor`]) reports **Fahrenheit** through a
//! differently named method and cannot be changed. The
//! [`FahrenheitToCelsiusAdapter`] wraps the old sensor and implements the new
//! trait, so callers never learn that a legacy device is involved.
//!
//! In Rust an adapter is usually a small wrapper struct (a "newtype") that
//! implements the target trait by delegating to the wrapped value.
//!
//! Author: Animesh Kumar Dubey

/// The interface the rest of the program is written against.
pub trait TemperatureSensor {
    /// A stable identifier for the device.
    fn sensor_id(&self) -> String;
    /// The current temperature in degrees Celsius.
    fn read_celsius(&self) -> f64;
}

/// A modern sensor that already speaks Celsius (no adapter needed).
#[derive(Debug, Clone, PartialEq)]
pub struct CelsiusSensor {
    id: String,
    celsius: f64,
}

impl CelsiusSensor {
    /// A sensor that always reports `celsius`.
    pub fn new(id: &str, celsius: f64) -> Self {
        CelsiusSensor {
            id: id.to_string(),
            celsius,
        }
    }
}

impl TemperatureSensor for CelsiusSensor {
    fn sensor_id(&self) -> String {
        self.id.clone()
    }

    fn read_celsius(&self) -> f64 {
        self.celsius
    }
}

/// Third-party code with an incompatible interface. Treat it as read-only:
/// the point of the pattern is that we cannot (or should not) edit it.
#[derive(Debug, Clone, PartialEq)]
pub struct LegacyFahrenheitSensor {
    serial_number: u32,
    fahrenheit: f64,
}

impl LegacyFahrenheitSensor {
    /// A legacy device with a numeric serial number and a fixed reading.
    pub fn new(serial_number: u32, fahrenheit: f64) -> Self {
        LegacyFahrenheitSensor {
            serial_number,
            fahrenheit,
        }
    }

    /// The legacy API: temperature in degrees Fahrenheit.
    pub fn get_temperature_f(&self) -> f64 {
        self.fahrenheit
    }

    /// The legacy API: a numeric serial number instead of a string id.
    pub fn serial_number(&self) -> u32 {
        self.serial_number
    }
}

/// Makes a [`LegacyFahrenheitSensor`] usable wherever a [`TemperatureSensor`]
/// is expected.
///
/// ```
/// use designpatterns::structural::adapter::*;
/// let adapted = FahrenheitToCelsiusAdapter::new(LegacyFahrenheitSensor::new(7, 212.0));
/// assert_eq!(adapted.read_celsius(), 100.0);
/// assert_eq!(adapted.sensor_id(), "legacy-7");
/// ```
#[derive(Debug, Clone, PartialEq)]
pub struct FahrenheitToCelsiusAdapter {
    legacy: LegacyFahrenheitSensor,
}

impl FahrenheitToCelsiusAdapter {
    /// Wraps (takes ownership of) the legacy sensor.
    pub fn new(legacy: LegacyFahrenheitSensor) -> Self {
        FahrenheitToCelsiusAdapter { legacy }
    }

    /// Gives back the wrapped sensor, e.g. to call a legacy-only method.
    pub fn into_inner(self) -> LegacyFahrenheitSensor {
        self.legacy
    }
}

/// Converts Fahrenheit to Celsius: `(f - 32) * 5 / 9`.
pub fn fahrenheit_to_celsius(fahrenheit: f64) -> f64 {
    (fahrenheit - 32.0) * 5.0 / 9.0
}

impl TemperatureSensor for FahrenheitToCelsiusAdapter {
    fn sensor_id(&self) -> String {
        // Translating the id format is part of adapting the interface too.
        format!("legacy-{}", self.legacy.serial_number())
    }

    fn read_celsius(&self) -> f64 {
        fahrenheit_to_celsius(self.legacy.get_temperature_f())
    }
}

/// Mean temperature of any mix of sensors, or `None` for an empty slice.
/// It works on adapted and native sensors alike, which is the payoff.
pub fn average_celsius(sensors: &[&dyn TemperatureSensor]) -> Option<f64> {
    if sensors.is_empty() {
        return None;
    }
    let total: f64 = sensors.iter().map(|s| s.read_celsius()).sum();
    Some(total / sensors.len() as f64)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn close(a: f64, b: f64) -> bool {
        (a - b).abs() < 1e-9
    }

    #[test]
    fn converts_known_points() {
        assert!(close(fahrenheit_to_celsius(32.0), 0.0));
        assert!(close(fahrenheit_to_celsius(212.0), 100.0));
        assert!(close(fahrenheit_to_celsius(-40.0), -40.0));
        assert!(close(fahrenheit_to_celsius(98.6), 37.0));
    }

    #[test]
    fn adapter_implements_the_target_trait() {
        let adapter = FahrenheitToCelsiusAdapter::new(LegacyFahrenheitSensor::new(42, 50.0));
        assert_eq!(adapter.sensor_id(), "legacy-42");
        assert!(close(adapter.read_celsius(), 10.0));
    }

    #[test]
    fn adapter_and_native_sensor_mix() {
        let legacy = FahrenheitToCelsiusAdapter::new(LegacyFahrenheitSensor::new(1, 68.0));
        let modern = CelsiusSensor::new("lab", 30.0);
        let avg = average_celsius(&[&legacy, &modern]).unwrap();
        assert!(close(avg, 25.0));
        assert_eq!(average_celsius(&[]), None);
    }

    #[test]
    fn into_inner_returns_the_legacy_sensor() {
        let adapter = FahrenheitToCelsiusAdapter::new(LegacyFahrenheitSensor::new(3, 1.5));
        assert_eq!(adapter.into_inner().get_temperature_f(), 1.5);
    }
}
