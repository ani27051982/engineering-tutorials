package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.degradation.backend.Fault;
import com.tutorials.degradation.core.Config;
import com.tutorials.degradation.http.Json;
import com.tutorials.degradation.metrics.Metrics;
import com.tutorials.degradation.model.Dependency;
import com.tutorials.degradation.sim.World;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The Prometheus scrape of the page service and the small JSON codec.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MetricsAndJsonTest {

    @Test
    void theScrapeCountsPagesComponentsCallsAndRevenue() {
        World w = World.eu(Config.defaults());
        Metrics m = new Metrics();
        w.pages().registerMetrics(m);
        w.render("eu", "sku-1", 1);
        w.fault(Fault.hang("eu", Dependency.ADS, 2, 100));
        w.render("eu", "sku-1", 3);
        String scrape = m.scrape();
        for (String line : List.of(
                "page_requests_total{region=\"eu\",status=\"full\"} 1",
                "page_requests_total{region=\"eu\",status=\"degraded\"} 1",
                "page_requests_total{region=\"eu\",status=\"failed\"} 0",
                "page_brownout_level{region=\"eu\"} 0",
                "page_write_path_available{region=\"eu\"} 1")) {
            assertTrue(scrape.contains(line + "\n"), "missing " + line + " in\n" + scrape);
        }
        assertTrue(scrape.contains("page_dependency_calls_total{dependency=\"ads\",outcome=\"timeout\"} 1"), scrape);
        assertTrue(scrape.contains("page_components_total{dependency=\"ads\",source=\"hidden\"} 1"), scrape);
        assertTrue(scrape.contains("# TYPE page_requests_total counter"));
        assertTrue(scrape.contains("page_latency_seconds_bucket{"));
        assertEquals(scrape, m.scrape(), "a second scrape with no traffic in between is identical");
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
