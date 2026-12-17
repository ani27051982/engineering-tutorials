package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.outbox.metrics.Counter;
import com.tutorials.outbox.metrics.LatencyHistogram;
import com.tutorials.outbox.metrics.Metrics;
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
    void onePausedRequestMovesTheP99ButHardlyTheMean() {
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
        m.counter("outbox_produce_requests_total", "Produce requests", "result", "ok").add(3);
        m.counter("outbox_produce_requests_total", "Produce requests", "result", "error").inc();
        m.gauge("outbox_under_replicated_partitions", "URP", () -> 2);
        m.gauge("outbox_consumer_lag", "Lag", () -> List.of(
                new Metrics.Sample(lag("orders-1"), 7),
                new Metrics.Sample(lag("orders-0"), 0)));
        m.histogram("outbox_request_latency_seconds", "Latency", "op", "produce").record(2_000);
        String text = m.scrape();
        assertTrue(text.contains("# TYPE outbox_produce_requests_total counter\n"));
        assertTrue(text.contains("outbox_produce_requests_total{result=\"error\"} 1\n"));
        assertTrue(text.contains("outbox_produce_requests_total{result=\"ok\"} 3\n"));
        assertTrue(text.contains("# TYPE outbox_under_replicated_partitions gauge\noutbox_under_replicated_partitions 2\n"));
        assertTrue(text.indexOf("partition=\"orders-0\"") < text.indexOf("partition=\"orders-1\""),
                "samples sorted by labels");
        assertTrue(text.contains("outbox_consumer_lag{group=\"billing\",partition=\"orders-1\"} 7\n"));
        assertTrue(text.contains("# TYPE outbox_request_latency_seconds histogram\n"));
        assertTrue(text.contains("outbox_request_latency_seconds_bucket{op=\"produce\",le=\"0.001\"} 0\n"));
        assertTrue(text.contains("outbox_request_latency_seconds_bucket{op=\"produce\",le=\"0.0025\"} 1\n"));
        assertTrue(text.contains("outbox_request_latency_seconds_bucket{op=\"produce\",le=\"+Inf\"} 1\n"));
        assertTrue(text.contains("outbox_request_latency_seconds_count{op=\"produce\"} 1\n"));
        assertTrue(text.contains("outbox_request_latency_seconds_sum{op=\"produce\"} 0.002\n"));
        assertTrue(text.contains("outbox_request_latency_quantile_seconds{op=\"produce\",quantile=\"0.99\"} 0.002\n"));
    }

    private static Map<String, String> lag(String partition) {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("group", "billing");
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
