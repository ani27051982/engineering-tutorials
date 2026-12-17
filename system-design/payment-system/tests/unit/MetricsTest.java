package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.payments.metrics.LatencyHistogram;
import com.tutorials.payments.metrics.Metrics;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The metrics registry and its Prometheus text output.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MetricsTest {

    @Test
    void countersGaugesAndHistogramsRenderInThePrometheusTextFormat() {
        Metrics m = new Metrics();
        m.counter("payments_http_requests_total", "requests", "route", "POST /checkouts", "status", "201").add(3);
        m.gauge("ledger_imbalance_minor", "debits minus credits", () -> 0);
        m.gauge("psp_health", "success score", () -> List.of(new Metrics.Sample(Map.of("psp", "psp_b"), 0.5),
                new Metrics.Sample(Map.of("psp", "psp_a"), 1)));
        LatencyHistogram h = m.histogram("payments_http_request_seconds", "latency", "route", "GET /metrics");
        for (int i = 1; i <= 100; i++) {
            h.record(i * 1_000L);
        }
        String text = m.scrape();
        assertTrue(text.contains("# TYPE payments_http_requests_total counter\n"));
        assertTrue(text.contains("payments_http_requests_total{route=\"POST /checkouts\",status=\"201\"} 3\n"));
        assertTrue(text.contains("ledger_imbalance_minor 0\n"));
        assertTrue(text.indexOf("psp_health{psp=\"psp_a\"} 1") < text.indexOf("psp_health{psp=\"psp_b\"} 0.5"));
        assertTrue(text.contains("payments_http_request_seconds_count{route=\"GET /metrics\"} 100\n"));
        assertTrue(text.contains("payments_http_request_quantile_seconds{route=\"GET /metrics\",quantile=\"0.99\"}"));
    }

    @Test
    void percentilesComeFromTheRecordedSamples() {
        LatencyHistogram h = new LatencyHistogram();
        for (int i = 1; i <= 1_000; i++) {
            h.record(i);
        }
        assertEquals(500, h.percentileMicros(0.5), 1);
        assertEquals(990, h.percentileMicros(0.99), 1);
    }

    @Test
    void aNameCannotBeReusedForAnotherType() {
        Metrics m = new Metrics();
        m.counter("x_total", "x");
        assertThrows(IllegalStateException.class, () -> m.gauge("x_total", "x", () -> 1));
        assertThrows(IllegalArgumentException.class, () -> m.counter("bad name", "x"));
    }
}
