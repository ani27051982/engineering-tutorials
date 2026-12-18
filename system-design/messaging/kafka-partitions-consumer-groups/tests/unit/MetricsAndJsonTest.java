package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.kafka.core.Scheduler;
import com.tutorials.kafka.http.Json;
import com.tutorials.kafka.metrics.LatencyHistogram;
import com.tutorials.kafka.metrics.Metrics;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Metrics, JSON and the virtual clock.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MetricsAndJsonTest {

    @Test
    void theScrapeHasCountersHistogramsAndGauges() {
        Metrics m = new Metrics();
        m.counter("kafka_records_produced_total", "records", "topic", "events", "acks", "all").add(3);
        m.histogram("kafka_produce_seconds", "latency", "acks", "all").record(2_000);
        m.gauge("kafka_consumer_lag", "lag", () -> List.of(new Metrics.Sample(Map.of("group", "g"), 7)));
        String text = m.scrape();
        assertTrue(text.contains("kafka_records_produced_total{topic=\"events\",acks=\"all\"} 3"), text);
        assertTrue(text.contains("# TYPE kafka_produce_seconds histogram"), text);
        assertTrue(text.contains("kafka_consumer_lag{group=\"g\"} 7"), text);
    }

    @Test
    void percentilesComeFromTheRecordedValues() {
        LatencyHistogram h = new LatencyHistogram(1000);
        for (int i = 1; i <= 100; i++) {
            h.record(i * 1000L);
        }
        assertEquals(100, h.count());
        assertTrue(Math.abs(h.percentileMicros(0.5) - 50_000) <= 1_000);
        assertTrue(Math.abs(h.percentileMicros(0.99) - 99_000) <= 1_000);
    }

    @Test
    void jsonRoundTripsAndPrettyPrintsDeterministically() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", "user-1");
        m.put("value", "{\"seq\":1}");
        m.put("offset", 42L);
        m.put("ok", true);
        m.put("list", List.of(1L, "two"));
        String text = Json.write(m);
        assertEquals(m, Json.parseObject(text));
        assertEquals(Json.pretty(m), Json.pretty(Json.parseObject(text)));
        assertThrows(IllegalArgumentException.class, () -> Json.parseObject("{\"a\":"));
    }

    @Test
    void theSchedulerRunsTasksInTimeOrderAndTimersCanBeCancelled() {
        Scheduler s = new Scheduler();
        List<String> order = new ArrayList<>();
        s.schedule(30, () -> order.add("c"));
        s.schedule(10, () -> order.add("a"));
        Scheduler.Timer t = s.schedule(20, () -> order.add("b"));
        t.cancel();
        s.runUntil(100);
        assertEquals(List.of("a", "c"), order);
        assertEquals(100, s.now());
    }
}
