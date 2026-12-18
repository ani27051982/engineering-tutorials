// Author: Animesh Kumar Dubey
package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.tickets.http.Json;
import com.tutorials.tickets.metrics.LatencyHistogram;
import com.tutorials.tickets.metrics.Metrics;
import com.tutorials.tickets.service.TicketPlatform;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The Prometheus scrape of the platform, histogram percentiles and the small JSON codec.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MetricsAndJsonTest {

    @Test
    void theScrapeCountsHoldsBookingsAndTheMustBeZeroGauges() {
        TicketPlatform p = new TicketPlatform(new TicketPlatform.Settings());
        try {
            Metrics m = new Metrics();
            p.registerMetrics(m);
            String token = p.holds().hold("shw-mum-1", List.of("E7", "E8"), "u1", p.nowMicros()).token();
            var b = p.bookings().start("u1", "shw-mum-1", token, "k1", p.nowMicros()).booking();
            p.bookings().runToEnd(b, p::nowMicros);
            m.counter("tickets_http_requests_total", "HTTP requests", "route", "POST /holds", "status", "201").inc();
            String scrape = m.scrape();
            for (String line : List.of(
                    "tickets_holds_total{event=\"created\"} 1",
                    "tickets_holds_total{event=\"confirmed\"} 1",
                    "tickets_bookings_total{event=\"ended_confirmed\"} 1",
                    "tickets_bookings_total{event=\"tickets_issued\"} 2",
                    "tickets_seats_sold 2",
                    "tickets_seats_sold_twice 0",
                    "tickets_paid_without_tickets 0",
                    "tickets_charged_twice 0",
                    "tickets_hold_node_up{node=\"hold-hot-1\"} 1",
                    "tickets_http_requests_total{route=\"POST /holds\",status=\"201\"} 1")) {
                assertTrue(scrape.contains(line + "\n"), "missing " + line + " in\n" + scrape);
            }
            assertTrue(scrape.contains("# TYPE tickets_holds_total counter"));
            assertTrue(scrape.contains("# TYPE tickets_seats_sold_twice gauge"));
        } finally {
            p.stop();
        }
    }

    @Test
    void histogramPercentilesComeFromTheRecordedValues() {
        LatencyHistogram h = new LatencyHistogram();
        for (int i = 1; i <= 100; i++) {
            h.record(i * 1_000L);
        }
        assertEquals(100, h.count());
        assertTrue(Math.abs(h.percentileMicros(0.50) - 50_000) <= 1_000);
        assertTrue(Math.abs(h.percentileMicros(0.99) - 99_000) <= 1_000);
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
