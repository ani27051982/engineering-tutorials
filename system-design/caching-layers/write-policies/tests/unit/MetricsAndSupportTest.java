package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.writepolicies.metrics.LatencyHistogram;
import com.tutorials.writepolicies.metrics.Metrics;
import com.tutorials.writepolicies.support.Backoff;
import com.tutorials.writepolicies.support.VirtualClock;
import com.tutorials.writepolicies.support.Zipf;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The metrics registry (Prometheus text format) and the small support classes.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MetricsAndSupportTest {

    @Test
    void scrapeRendersCountersGaugesAndHistogramQuantiles() {
        Metrics m = new Metrics();
        m.counter("cache_requests_total", "requests", "policy", "write-back", "op", "read").add(3);
        m.gauge("cache_dirty_entries", "dirty", () -> List.of(new Metrics.Sample(Map.of("policy", "write-back"), 7)));
        LatencyHistogram h = m.histogram("cache_request_latency_seconds", "latency", "op", "read");
        for (int i = 1; i <= 100; i++) {
            h.record(i * 1_000L);
        }
        String text = m.scrape();
        assertTrue(text.contains("# TYPE cache_requests_total counter\n"));
        assertTrue(text.contains("cache_requests_total{policy=\"write-back\",op=\"read\"} 3\n"), text);
        assertTrue(text.contains("cache_dirty_entries{policy=\"write-back\"} 7\n"), text);
        assertTrue(text.contains("cache_request_latency_seconds_count{op=\"read\"} 100\n"), text);
        assertTrue(text.contains("cache_request_latency_quantile_seconds{op=\"read\",quantile=\"0.99\"}"), text);
    }

    @Test
    void histogramPercentilesAreNearTheTruth() {
        LatencyHistogram h = new LatencyHistogram();
        for (int i = 1; i <= 1_000; i++) {
            h.record(i);
        }
        assertEquals(1_000, h.count());
        assertTrue(Math.abs(h.percentileMicros(0.5) - 500) <= 10);
        assertTrue(Math.abs(h.percentileMicros(0.99) - 990) <= 10);
    }

    @Test
    void backoffGrowsToItsCapWithJitterBelowTheCeiling() {
        Backoff b = new Backoff(10_000, 1_000_000);
        assertEquals(10_000, b.ceiling(1));
        assertEquals(20_000, b.ceiling(2));
        assertEquals(1_000_000, b.ceiling(30));
        Random r = new Random(1);
        for (int attempt = 1; attempt < 20; attempt++) {
            long d = b.delay(attempt, r);
            assertTrue(d >= 0 && d <= b.ceiling(attempt));
        }
    }

    @Test
    void zipfIsSkewedAndDeterministicForASeed() {
        Zipf a = new Zipf(1_000, 1.1, new Random(5));
        Zipf b = new Zipf(1_000, 1.1, new Random(5));
        int top = 0;
        for (int i = 0; i < 10_000; i++) {
            int k = a.next();
            assertEquals(k, b.next());
            if (k <= 10) {
                top++;
            }
        }
        assertTrue(top > 4_000, "the 10 hottest of 1,000 keys get over 40% of requests: " + top);
    }

    @Test
    void virtualClockMovesOnlyWhenTold() {
        VirtualClock c = new VirtualClock();
        long t = c.micros();
        assertEquals(t, c.micros());
        c.advanceMillis(5);
        assertEquals(t + 5_000, c.micros());
    }
}
