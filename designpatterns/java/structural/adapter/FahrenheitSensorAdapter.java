package structural.adapter;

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
}
