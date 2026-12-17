package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.ridesharing.metrics.Counter;
import com.tutorials.ridesharing.metrics.LatencyHistogram;
import com.tutorials.ridesharing.metrics.Metrics;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Observability: counters, the latency histogram's percentiles and the Prometheus text.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MetricsTest {

    @Test
    void percentilesUseNearestRank() {
        LatencyHistogram h = new LatencyHistogram();
        for (int i = 1; i <= 100; i++) {
            h.record(i * 1_000L); // 1 ms .. 100 ms
        }
        assertEquals(50_000, h.percentileMicros(0.50));
        assertEquals(95_000, h.percentileMicros(0.95));
        assertEquals(99_000, h.percentileMicros(0.99));
        assertEquals(100_000, h.percentileMicros(1.0));
        assertEquals(100, h.count());
        assertEquals(5_050_000, h.sumMicros());
    }

    @Test
    void oneSlowDispatchSearchMovesTheP99ButHardlyTheMean() {
        LatencyHistogram h = new LatencyHistogram();
        for (int i = 0; i < 98; i++) {
            h.record(1_000);
        }
        h.record(120_000);
        h.record(130_000);
        assertEquals(1_000, h.percentileMicros(0.50));
        assertEquals(120_000, h.percentileMicros(0.99));
        assertTrue(h.sumMicros() / h.count() < 4_000, "the mean stays below 4 ms");
    }

    @Test
    void windowKeepsOnlyRecentSamplesForPercentilesButCountsEverything() {
        LatencyHistogram h = new LatencyHistogram(4);
        for (long v : new long[] {900_000, 900_000, 10, 20, 30, 40}) {
            h.record(v);
        }
        assertEquals(40, h.percentileMicros(1.0), "the two old slow samples left the window");
        assertEquals(6, h.count());
        assertThrows(IllegalArgumentException.class, () -> h.record(-1));
        assertThrows(IllegalArgumentException.class, () -> h.percentileMicros(0));
        assertEquals(0, new LatencyHistogram().percentileMicros(0.5), "empty histogram reports 0");
    }

    @Test
    void bucketsAreCumulative() {
        LatencyHistogram h = new LatencyHistogram();
        h.record(50);        // <= 0.1 ms
        h.record(400);       // <= 0.5 ms
        h.record(400);
        h.record(20_000_000); // above every bound: +Inf only
        long[] c = h.cumulativeBuckets();
        assertEquals(1, c[0]);
        assertEquals(3, c[2]);
        assertEquals(3, c[c.length - 2]);
        assertEquals(4, c[c.length - 1]);
    }

    @Test
    void counterOnlyGoesUp() {
        Counter c = new Counter();
        c.inc();
        c.add(4);
        assertEquals(5, c.value());
        assertThrows(IllegalArgumentException.class, () -> c.add(-1));
    }

    @Test
    void scrapeRendersPrometheusTextFormat() {
        Metrics m = new Metrics();
        m.counter("rides_trip_requests_total", "Trip requests", "result", "ok").add(3);
        m.counter("rides_trip_requests_total", "Trip requests", "result", "error").inc();
        m.gauge("rides_drivers_online", "Drivers online", () -> 2);
        m.gauge("rides_partition_pings", "Pings per partition", () -> List.of(
                new Metrics.Sample(partition("1"), 7),
                new Metrics.Sample(partition("0"), 0)));
        m.histogram("rides_request_latency_seconds", "Latency", "op", "ping").record(2_000);
        String text = m.scrape();
        assertTrue(text.contains("# TYPE rides_trip_requests_total counter\n"));
        assertTrue(text.contains("rides_trip_requests_total{result=\"error\"} 1\n"));
        assertTrue(text.contains("rides_trip_requests_total{result=\"ok\"} 3\n"));
        assertTrue(text.contains("# TYPE rides_drivers_online gauge\nrides_drivers_online 2\n"));
        assertTrue(text.indexOf("partition=\"0\"") < text.indexOf("partition=\"1\""),
                "samples sorted by labels");
        assertTrue(text.contains("rides_partition_pings{city=\"berlin\",partition=\"1\"} 7\n"));
        assertTrue(text.contains("# TYPE rides_request_latency_seconds histogram\n"));
        assertTrue(text.contains("rides_request_latency_seconds_bucket{op=\"ping\",le=\"0.001\"} 0\n"));
        assertTrue(text.contains("rides_request_latency_seconds_bucket{op=\"ping\",le=\"0.0025\"} 1\n"));
        assertTrue(text.contains("rides_request_latency_seconds_bucket{op=\"ping\",le=\"+Inf\"} 1\n"));
        assertTrue(text.contains("rides_request_latency_seconds_count{op=\"ping\"} 1\n"));
        assertTrue(text.contains("rides_request_latency_seconds_sum{op=\"ping\"} 0.002\n"));
        assertTrue(text.contains("rides_request_latency_quantile_seconds{op=\"ping\",quantile=\"0.99\"} 0.002\n"));
    }

    private static Map<String, String> partition(String partition) {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("city", "berlin");
        labels.put("partition", partition);
        return labels;
    }

    @Test
    void labelValuesAreEscapedAndNamesValidated() {
        Metrics m = new Metrics();
        m.counter("x_total", "x", "path", "a\"b\\c").inc();
        assertTrue(m.scrape().contains("x_total{path=\"a\\\"b\\\\c\"} 1"));
        assertThrows(IllegalArgumentException.class, () -> m.counter("bad-name", "x"));
        assertThrows(IllegalStateException.class, () -> m.gauge("x_total", "x", () -> 1));
    }
}
