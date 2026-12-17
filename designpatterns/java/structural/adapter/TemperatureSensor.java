package structural.adapter;

/**
 * The interface our application expects: temperatures in degrees Celsius.
 *
 * @author Animesh Kumar Dubey
 */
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
