package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.architectures.metrics.LatencyHistogram;
import com.tutorials.architectures.metrics.Metrics;
import com.tutorials.architectures.micro.ServiceRegistry;
import com.tutorials.architectures.support.Backoff;
import com.tutorials.architectures.support.VirtualClock;
import com.tutorials.architectures.support.Zipf;
import com.tutorials.architectures.tracing.TraceContext;
import com.tutorials.architectures.tracing.Tracer;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The metrics registry (Prometheus text format), tracing contexts, the service registry and
 * the small support classes.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MetricsAndSupportTest {

    @Test
    void scrapeRendersCountersGaugesAndHistogramQuantiles() {
        Metrics m = new Metrics();
        m.counter("http_requests_total", "requests", "service", "shop", "route", "/checkout", "status", "201").add(3);
        m.gauge("saga_unfinished", "unfinished sagas", () -> List.of(new Metrics.Sample(Map.of("service", "orders"),
                2)));
        LatencyHistogram h = m.histogram("http_request_latency_seconds", "latency", "route", "/checkout");
        for (int i = 1; i <= 100; i++) {
            h.record(i * 1_000L);
        }
        String text = m.scrape();
        assertTrue(text.contains("# TYPE http_requests_total counter\n"), text);
        assertTrue(text.contains("http_requests_total{service=\"shop\",route=\"/checkout\",status=\"201\"} 3\n"),
                text);
        assertTrue(text.contains("saga_unfinished{service=\"orders\"} 2\n"), text);
        assertTrue(text.contains("http_request_latency_seconds_count{route=\"/checkout\"} 100\n"), text);
        assertTrue(text.contains("http_request_latency_quantile_seconds{route=\"/checkout\",quantile=\"0.99\"}"), text);
    }

    @Test
    void histogramPercentilesAreClose() {
        LatencyHistogram h = new LatencyHistogram();
        for (int i = 1; i <= 1000; i++) {
            h.record(i);
        }
        assertEquals(500, h.percentileMicros(0.5), 30);
        assertEquals(990, h.percentileMicros(0.99), 30);
        assertEquals(1000, h.count());
    }

    @Test
    void traceparentRoundTripsAndBadHeadersStartANewTrace() {
        Tracer t = new Tracer(new VirtualClock(), 1);
        TraceContext c = new TraceContext(t.newTraceId(), t.newSpanId());
        assertEquals(c, TraceContext.parse(c.header()));
        assertTrue(c.header().matches("00-[0-9a-f]{32}-[0-9a-f]{16}-01"));
        assertNull(TraceContext.parse("garbage"));
        assertNull(TraceContext.parse(null));
        assertNotEquals(t.newSpanId(), t.newSpanId());
    }

    @Test
    void tracerIdsAreDeterministicForASeed() {
        assertEquals(new Tracer(new VirtualClock(), 5).newTraceId(), new Tracer(new VirtualClock(), 5).newTraceId());
    }

    @Test
    void registryDropsAnInstanceWhoseHeartbeatsStop() {
        VirtualClock clock = new VirtualClock();
        ServiceRegistry r = new ServiceRegistry(clock, 3_000_000);
        r.register("payments", "payments-1", "http://127.0.0.1:1");
        r.register("payments", "payments-2", "http://127.0.0.1:2");
        assertEquals(2, r.healthy("payments").size());
        clock.advance(2_000_000);
        r.heartbeat("payments-2");
        clock.advance(2_000_000);
        assertEquals(List.of("payments-2"), r.healthy("payments").stream().map(ServiceRegistry.Instance::id).toList());
        r.deregister("payments-2");
        assertTrue(r.healthy("payments").isEmpty());
        assertFalse(r.heartbeat("payments-2"), "a deregistered instance must register again");
    }

    @Test
    void backoffGrowsAndIsCapped() {
        Backoff b = new Backoff(10, 100);
        Random rnd = new Random(1);
        assertTrue(b.delay(1, rnd) <= 10);
        assertTrue(b.delay(10, rnd) <= 100);
        assertEquals(100, b.ceiling(10));
    }

    @Test
    void zipfFavoursTheFirstItems() {
        Zipf z = new Zipf(200, 1.0, new Random(3));
        int first = 0;
        for (int i = 0; i < 10_000; i++) {
            int v = z.next();
            assertTrue(v >= 1 && v <= 200);
            if (v == 1) {
                first++;
            }
        }
        assertEquals(0.17, first / 10_000.0, 0.02, "1 / H(200)");
    }

    @Test
    void virtualClockOnlyMovesWhenTold() {
        VirtualClock c = new VirtualClock(5);
        assertEquals(5, c.micros());
        c.advanceMillis(2);
        assertEquals(2_005, c.micros());
    }
}
