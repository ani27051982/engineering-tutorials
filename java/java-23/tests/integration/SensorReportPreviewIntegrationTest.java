package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java23.preview.gatherers.GatherersExample;
import com.tutorials.java23.preview.primitivepatterns.PrimitivePatternsExample;
import com.tutorials.java23.preview.primitivepatterns.PrimitivePatternsExample.Reading;
import java.util.List;
import java.util.concurrent.StructuredTaskScope;
import java.util.stream.Gatherers;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration scenario using four Java 23 previews together: a sensor report service.
 * <ol>
 *   <li>a request id is bound with a {@link ScopedValue} (JEP 481) for the whole request;</li>
 *   <li>two sensors are read in parallel inside a {@link StructuredTaskScope} (JEP 480), whose
 *       subtasks inherit the request id;</li>
 *   <li>readings arrive as {@code double} (as from JSON) and are described with primitive
 *       patterns (JEP 455): whole numbers print as ints;</li>
 *   <li>the series is smoothed with gatherers (JEP 473): moving average and running maximum.</li>
 * </ol>
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class SensorReportPreviewIntegrationTest {

    /** The current request; read by the "sensor drivers" without being passed to them. */
    private static final ScopedValue<String> REQUEST = ScopedValue.newInstance();

    /**
     * Pretends to read a sensor; the result is tagged with the request id from the scoped value.
     *
     * @param sensor sensor name
     * @param values readings to return
     * @return the readings, tagged
     */
    private static Tagged read(String sensor, List<Double> values) {
        return new Tagged(REQUEST.get() + "/" + sensor, values);
    }

    /**
     * Readings of one sensor plus the tag that proves which request produced them.
     *
     * @param tag request id and sensor name
     * @param values the readings
     */
    record Tagged(String tag, List<Double> values) {
    }

    /** The whole pipeline, end to end. */
    @Test
    void reportForOneRequest() throws Exception {
        String report = ScopedValue.where(REQUEST, "req-42").call(() -> {
            try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
                var inside = scope.fork(() -> read("inside", List.of(20.0, 21.5, 22.0, 23.0)));
                var outside = scope.fork(() -> read("outside", List.of(-1.0, 0.5, 2.0, 3.0)));
                scope.join().throwIfFailed();
                return summarize(inside.get()) + "\n" + summarize(outside.get());
            }
        });
        assertEquals("""
                req-42/inside: [whole 20, fraction 21.5, whole 22, whole 23] avg2=[20.75, 21.75, 22.5] max=[20.0, 21.5, 22.0, 23.0]
                req-42/outside: [whole -1, fraction 0.5, whole 2, whole 3] avg2=[-0.25, 1.25, 2.5] max=[-1.0, 0.5, 2.0, 3.0]""",
                report);
    }

    /** A failing sensor cancels the request: the failure surfaces, no partial report is built. */
    @Test
    void failingSensorFailsTheRequest() {
        Exception e = org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () ->
                ScopedValue.where(REQUEST, "req-43").call(() -> {
                    try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
                        scope.fork(() -> read("inside", List.of(1.0)));
                        scope.fork(() -> {
                            throw new IllegalStateException("sensor offline");
                        });
                        scope.join().throwIfFailed();
                        return "unreachable";
                    }
                }));
        assertEquals("sensor offline", e.getCause().getMessage());
    }

    /**
     * Builds one report line.
     *
     * @param tagged a sensor's readings
     * @return "tag: [descriptions] avg2=[...] max=[...]"
     */
    private static String summarize(Tagged tagged) {
        List<String> described = tagged.values().stream()
                .map(v -> PrimitivePatternsExample.describe(new Reading(v)))
                .toList();
        List<Double> movingAverage = tagged.values().stream()
                .gather(Gatherers.windowSliding(2))
                .map(w -> (w.get(0) + w.get(1)) / 2)
                .toList();
        List<Double> runningMax = tagged.values().stream()
                .gather(Gatherers.scan(() -> Double.NEGATIVE_INFINITY, Math::max))
                .toList();
        // The batching gatherer from the example is reused to prove composition across packages.
        assertEquals(1, tagged.values().stream().map(String::valueOf)
                .gather(GatherersExample.batchByLength(100)).count());
        return tagged.tag() + ": " + described + " avg2=" + movingAverage + " max=" + runningMax;
    }
}
