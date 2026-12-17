package structural.adapter;

/**
 * A third-party (or old) sensor class we cannot change. It speaks Fahrenheit and uses its own
 * method names, so it does not fit {@link TemperatureSensor}.
 *
 * @author Animesh Kumar Dubey
 */
public final class LegacyFahrenheitSensor {

    private final String serialNumber;
    private double fahrenheit;

    /**
     * Creates a sensor with an initial reading.
     *
     * @param serialNumber vendor serial number
     * @param fahrenheit initial reading in degrees Fahrenheit
     */
    public LegacyFahrenheitSensor(String serialNumber, double fahrenheit) {
        this.serialNumber = serialNumber;
        this.fahrenheit = fahrenheit;
    }

    /**
     * Vendor API: current reading.
     *
     * @return degrees Fahrenheit
     */
    public double getTemperatureFahrenheit() {
        return fahrenheit;
    }

    /**
     * Vendor API: serial number.
     *
     * @return the serial number
     */
    public String getSerialNumber() {
        return serialNumber;
    }

    /**
     * Simulates the physical temperature changing (used by tests and demos).
     *
     * @param fahrenheit new reading in degrees Fahrenheit
     */
    public void simulateReading(double fahrenheit) {
        this.fahrenheit = fahrenheit;
    }
}
