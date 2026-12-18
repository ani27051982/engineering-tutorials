package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.parking.core.SiteLayout;
import com.tutorials.parking.examples.Lab;
import com.tutorials.parking.http.Json;
import com.tutorials.parking.metrics.LatencyHistogram;
import com.tutorials.parking.metrics.Metrics;
import com.tutorials.parking.metrics.RateWindow;
import com.tutorials.parking.model.GeoPoint;
import com.tutorials.parking.model.Vehicle;
import com.tutorials.parking.service.ParkingService;
import com.tutorials.parking.service.ServiceConfig;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Counters, histograms, the Prometheus text the service exposes, and the JSON codec.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MetricsAndJsonTest {

    @Test
    void histogramPercentilesAndPrometheusText() {
        Metrics m = new Metrics();
        LatencyHistogram h = m.histogram("op_seconds", "test", "op", "entry");
        for (int i = 1; i <= 1_000; i++) {
            h.record(i * 10L);
        }
        assertTrue(h.percentileMicros(0.5) >= 4_000 && h.percentileMicros(0.5) <= 6_000);
        assertTrue(h.percentileMicros(0.99) >= 9_000);
        m.counter("things_total", "test", "kind", "a").inc();
        String text = m.scrape();
        assertTrue(text.contains("# TYPE op_seconds histogram"));
        assertTrue(text.contains("op_seconds_count{op=\"entry\"} 1000"));
        assertTrue(text.contains("things_total{kind=\"a\"} 1"));
        assertTrue(text.contains("op_quantile_seconds") || text.contains("quantile=\"0.99\""));
    }

    @Test
    void rateWindowCountsTheLastMinute() {
        RateWindow w = new RateWindow();
        for (int i = 0; i < 90; i++) {
            w.add(i * 1_000L);
        }
        assertEquals(60, w.perMinute(89_000), 1);
    }

    @Test
    void theServiceExposesOccupancyEntriesAndOperationLatency() {
        Lab lab = new Lab(new ServiceConfig(), Lab.at(9, 0), List.of(
                SiteLayout.uniform("s1", "Test", new GeoPoint(52, 5), 1, SiteLayout.standardFloor())));
        ParkingService s = lab.service;
        Metrics m = new Metrics();
        s.registerMetrics(m);
        String id = s.enter("s1", "E1", Vehicle.ev("EV1"), null, "k").str("ticketId");
        lab.advanceMinutes(60);
        lab.scripted.next("before", "decline");
        s.exit("s1", "X1", id, 0, "x");
        String text = m.scrape();
        assertTrue(text.contains("parking_spots{floor=\"0\",site=\"s1\",state=\"occupied\",type=\"ev\"} 1"), text);
        assertTrue(text.contains("parking_occupancy_ratio{site=\"s1\"}"));
        assertTrue(text.contains("parking_entries_total{site=\"s1\",gate=\"E1\",result=\"ok\"} 1")
                || text.contains("parking_entries_total{gate=\"E1\",result=\"ok\",site=\"s1\"} 1"), text);
        assertTrue(text.contains("parking_payment_failures_total{reason=\"timeout\"} 1"), text);
        assertTrue(text.contains("parking_payment_failures_total{reason=\"declined\"} 1"), text);
        assertTrue(text.contains("parking_gate_operation_seconds_count{op=\"entry\"} 1"));
        assertTrue(text.contains("parking_double_assignments_total 0"));
    }

    @Test
    void jsonRoundTrip() {
        Map<String, Object> m = Json.parseObject("{\"a\":1,\"b\":[true,null,\"x\\\"y\"],\"c\":{\"d\":2.5}}");
        assertEquals(1L, ((Number) m.get("a")).longValue());
        assertEquals(m, Json.parseObject(Json.write(m)));
    }
}
