package structural.adapter;

import java.util.List;

/**
 * Makes a {@link LegacyFahrenheitSensor} usable wherever a {@link TemperatureSensor} is expected:
 * the (object) Adapter pattern.
 *
 * <p>The adapter <em>wraps</em> the legacy object (composition) instead of extending it, so it
 * works even though the legacy class is {@code final}, and it converts units on every read
 * rather than caching, so it always reflects the live sensor.
 *
 * @author Animesh Kumar Dubey
 */
public final class FahrenheitSensorAdapter implements TemperatureSensor {

    private final LegacyFahrenheitSensor legacy;

    /**
     * Wraps a legacy sensor.
     *
     * @param legacy the sensor to adapt, not null
     * @throws IllegalArgumentException if {@code legacy} is null
     */
    public FahrenheitSensorAdapter(LegacyFahrenheitSensor legacy) {
        if (legacy == null) {
            throw new IllegalArgumentException("legacy sensor must not be null");
        }
        this.legacy = legacy;
    }

    /**
     * Converts Fahrenheit to Celsius: {@code (f - 32) * 5 / 9}.
     *
     * @param fahrenheit degrees Fahrenheit
     * @return degrees Celsius
     */
    public static double fahrenheitToCelsius(double fahrenheit) {
        return (fahrenheit - 32.0) * 5.0 / 9.0;
    }

    @Override
    public double readCelsius() {
        return fahrenheitToCelsius(legacy.getTemperatureFahrenheit());
    }

    @Override
    public String sensorId() {
        return "legacy-" + legacy.getSerialNumber();
    }

    /**
     * Runnable demo of the Adapter lesson: a legacy Fahrenheit sensor is wrapped so that code
     * written against {@link TemperatureSensor} reads Celsius; the adapter reads the legacy sensor
     * live on every call, and a missing sensor is rejected.
     *
     * <p>Run from {@code designpatterns/java}:
     * {@code make run CLASS=structural.adapter.FahrenheitSensorAdapter}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Adapter: FahrenheitSensorAdapter ==");
        LegacyFahrenheitSensor legacy = new LegacyFahrenheitSensor("SN-9", 98.6);
        TemperatureSensor sensor = new FahrenheitSensorAdapter(legacy);
        System.out.println("legacy SN-9 reads " + legacy.getTemperatureFahrenheit() + " F -> adapter "
                + sensor.sensorId() + " reads " + String.format("%.1f", sensor.readCelsius()) + " C");
        // The adapter keeps no copy of the reading, so a new legacy value shows up immediately.
        legacy.simulateReading(212);
        System.out.println("simulateReading(212) -> readCelsius() = " + String.format("%.1f", sensor.readCelsius()));
        for (double f : List.of(32.0, -40.0, 0.0)) {
            System.out.println("fahrenheitToCelsius(" + f + ") -> " + String.format("%.2f", fahrenheitToCelsius(f)));
        }
        try {
            new FahrenheitSensorAdapter(null);
        } catch (IllegalArgumentException e) {
            System.out.println("new FahrenheitSensorAdapter(null) -> error: " + e.getMessage());
        }
    }
}
