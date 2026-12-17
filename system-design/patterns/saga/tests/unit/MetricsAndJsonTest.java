package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.saga.core.Mode;
import com.tutorials.saga.http.Json;
import com.tutorials.saga.metrics.Metrics;
import com.tutorials.saga.system.SagaSystem;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The Prometheus scrape of a saga system and the small JSON codec.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MetricsAndJsonTest {

    @Test
    void theScrapeCountsSagasByModeAndOutcome() {
        SagaSystem s = World.system(World.quiet());
        Metrics m = new Metrics();
        s.registerMetrics(m);
        World.run(s, Mode.ORCHESTRATION, World.order("o-1"), 1_000);
        World.run(s, Mode.CHOREOGRAPHY, World.order("o-2", "sku-1", 1, "tok_decline", null), 1_000);
        String scrape = m.scrape();
        for (String line : List.of(
                "saga_started_total{mode=\"orchestration\"} 1",
                "saga_started_total{mode=\"choreography\"} 1",
                "saga_ended_total{mode=\"orchestration\",state=\"COMPLETED\"} 1",
                "saga_ended_total{mode=\"choreography\",state=\"COMPENSATED\"} 1",
                "saga_inconsistent 0",
                "inventory_imbalance_units 0")) {
            assertTrue(scrape.contains(line + "\n"), "missing " + line + " in\n" + scrape);
        }
        assertTrue(scrape.contains("# TYPE saga_started_total counter"));
    }

    @Test
    void jsonRoundTripsAndPrettyPrintsDeterministically() {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("a", 1);
        v.put("b", List.of("x", true));
        v.put("c", null);
        v.put("d", "quote \" and \\ and \n");
        String text = Json.write(v);
        assertEquals(v.get("d"), Json.parseObject(text).get("d"));
        assertEquals(Json.parseObject(text), Json.parseObject(Json.pretty(v)));
        assertEquals("{\n  \"a\": 1,\n  \"b\": [\n    \"x\",\n    true\n  ],\n  \"c\": null,\n  \"d\": \"quote \\\" and "
                + "\\\\ and \\n\"\n}", Json.pretty(v));
    }
}
