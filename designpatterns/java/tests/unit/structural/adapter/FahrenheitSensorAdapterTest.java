package unit.structural.adapter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import structural.adapter.FahrenheitSensorAdapter;
import structural.adapter.LegacyFahrenheitSensor;
import structural.adapter.TemperatureSensor;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Unit tests for FahrenheitSensorAdapter.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FahrenheitSensorAdapterTest {

    private static final double EPS = 1e-9;

    @ParameterizedTest
    @CsvSource({"32, 0", "212, 100", "-40, -40", "98.6, 37"})
    void convertsKnownPoints(double fahrenheit, double celsius) {
        TemperatureSensor sensor = new FahrenheitSensorAdapter(new LegacyFahrenheitSensor("A1", fahrenheit));
        assertEquals(celsius, sensor.readCelsius(), EPS);
    }

    @Test
    void readsTheLiveValueNotACachedOne() {
        LegacyFahrenheitSensor legacy = new LegacyFahrenheitSensor("A1", 32);
        TemperatureSensor sensor = new FahrenheitSensorAdapter(legacy);
        legacy.simulateReading(212);
        assertEquals(100, sensor.readCelsius(), EPS);
    }

    @Test
    void adaptsTheIdToo() {
        assertEquals("legacy-SN-9", new FahrenheitSensorAdapter(new LegacyFahrenheitSensor("SN-9", 0)).sensorId());
    }

    @Test
    void rejectsNull() {
        assertThrows(IllegalArgumentException.class, () -> new FahrenheitSensorAdapter(null));
    }
}
