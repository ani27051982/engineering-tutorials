// Author: Animesh Kumar Dubey
package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.pool.http.Json;
import com.tutorials.pool.metrics.LatencyHistogram;
import com.tutorials.pool.metrics.Metrics;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Prometheus text and the small JSON codec.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MetricsAndJsonTest {

    @Test
    void scrapeRendersCountersGaugesAndAttachedHistograms() {
        Metrics m = new Metrics();
        m.counter("x_requests_total", "requests", "route", "GET /a").inc();
        m.computed("pool_timeouts_total", "counter", "timeouts",
                () -> List.of(new Metrics.Sample(Map.of("pool", "p"), 3)));
        m.gauge("pool_pending", "waiting", () -> 2.0);
        LatencyHistogram h = new LatencyHistogram();
        h.record(1_000);
        h.record(3_000);
        m.attach("pool_acquire_wait_seconds", "wait", h, "pool", "p");
        String text = m.scrape();
        assertTrue(text.contains("# TYPE x_requests_total counter\nx_requests_total{route=\"GET /a\"} 1\n"), text);
        assertTrue(text.contains("pool_timeouts_total{pool=\"p\"} 3\n"), text);
        assertTrue(text.contains("# TYPE pool_pending gauge\npool_pending 2\n"), text);
        assertTrue(text.contains("pool_acquire_wait_seconds_count{pool=\"p\"} 2\n"), text);
        assertTrue(text.contains("pool_acquire_wait_quantile_seconds{pool=\"p\",quantile=\"0.99\"}"), text);
    }

    @Test
    void jsonRoundTripsMapsListsNumbersAndEscapes() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("user", "u-\"1\"");
        m.put("n", 5L);
        m.put("ms", 2.5);
        m.put("rows", List.of("a", "b"));
        m.put("ok", true);
        String text = Json.write(m);
        assertEquals("{\"user\":\"u-\\\"1\\\"\",\"n\":5,\"ms\":2.5,\"rows\":[\"a\",\"b\"],\"ok\":true}", text);
        assertEquals(m, Json.parseObject(text));
    }
}
