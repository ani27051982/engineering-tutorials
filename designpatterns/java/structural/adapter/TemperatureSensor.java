package structural.adapter;

/** The interface our application expects: temperatures in degrees Celsius. */
public interface TemperatureSensor {

    /**
     * Reads the current temperature.
     *
     * @return degrees Celsius
     */
    double readCelsius();

    /**
     * A stable identifier for logs and dashboards.
     *
     * @return the sensor id
     */
    String sensorId();
}
