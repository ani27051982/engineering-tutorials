package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tutorials.ridesharing.RideService;
import com.tutorials.ridesharing.http.RideHttpServer;
import com.tutorials.ridesharing.metrics.Metrics;
import com.tutorials.ridesharing.support.ManualClock;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.DoubleSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Over real HTTP: idempotent trip requests, request ids, one JSON log line per request,
 * and the Prometheus page at {@code GET /metrics}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpObservabilityTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TRIP = "{\"riderId\":\"r1\",\"pickup\":{\"lat\":52.52,\"lon\":13.405},"
            + "\"dropoff\":{\"lat\":52.57,\"lon\":13.405}}";

    private final HttpClient client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5)).build();
    private final ManualClock clock = new ManualClock(Instant.parse("2026-12-17T18:00:00Z"));
    private final List<String> log = new CopyOnWriteArrayList<>();
    private RideService rides;
    private RideHttpServer server;
    private String base;

    @BeforeEach
    void start() throws Exception {
        rides = new RideService(clock);
        server = new RideHttpServer(0, rides, new Metrics(), log::add, clock);
        server.start();
        base = "http://127.0.0.1:" + server.port();
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    private HttpResponse<String> send(String method, String path, String body, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (headers.length > 0) {
            b.headers(headers);
        }
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void aRetriedTripRequestWithTheSameKeyReturnsTheSameTrip() throws Exception {
        send("PUT", "/drivers/d1/location", "{\"lat\":52.5160,\"lon\":13.4060}");
        send("PUT", "/drivers/d2/location", "{\"lat\":52.5204,\"lon\":13.4055}");
        HttpResponse<String> first = send("POST", "/trips", TRIP, "Idempotency-Key", "k-1");
        HttpResponse<String> retry = send("POST", "/trips", TRIP, "Idempotency-Key", "k-1");
        assertEquals(201, first.statusCode());
        assertEquals(200, retry.statusCode());
        assertEquals("true", retry.headers().firstValue("Idempotent-Replay").orElse(""));
        JsonNode a = JSON.readTree(first.body());
        JsonNode b = JSON.readTree(retry.body());
        assertEquals(a.get("tripId"), b.get("tripId"));
        assertEquals(a.get("driverId"), b.get("driverId"), "the retry did not reserve a second driver");
        assertEquals(1, rides.trips().size());
        assertEquals("AVAILABLE", rides.drivers().get(a.get("driverId").asText().equals("d1") ? "d2" : "d1").name());

        HttpResponse<String> other = send("POST", "/trips", TRIP, "Idempotency-Key", "k-2");
        assertEquals(201, other.statusCode(), "a new key is a new ride");
        assertNotEquals(a.get("tripId"), JSON.readTree(other.body()).get("tripId"));
        assertEquals(201, send("POST", "/trips", TRIP).statusCode(), "no key: no deduplication");
        assertEquals(400, send("POST", "/trips", TRIP, "Idempotency-Key", " ").statusCode());
    }

    @Test
    void everyResponseCarriesARequestIdAndWritesOneJsonLogLine() throws Exception {
        HttpResponse<String> mine = send("GET", "/geohash?lat=52.52&lon=13.405&precision=6", null,
                "X-Request-Id", "abc-123");
        assertEquals("abc-123", mine.headers().firstValue("X-Request-Id").orElse(""));
        HttpResponse<String> generated = send("GET", "/trips/nope", null);
        assertEquals(404, generated.statusCode());
        String id = generated.headers().firstValue("X-Request-Id").orElse("");
        assertTrue(id.startsWith("req-"), id);
        assertTrue(send("GET", "/geohash?lat=1&lon=1", null, "X-Request-Id", "a b\"c")
                .headers().firstValue("X-Request-Id").orElse("").startsWith("req-"), "unsafe ids are replaced");

        assertEquals(3, log.size());
        JsonNode line = JSON.readTree(log.get(0));
        assertEquals("abc-123", line.get("requestId").asText());
        assertEquals("geohash", line.get("op").asText());
        assertEquals(200, line.get("status").asInt());
        assertEquals("INFO", line.get("level").asText());
        assertEquals("2026-12-17T18:00:00Z", line.get("ts").asText());
        JsonNode notFound = JSON.readTree(log.get(1));
        assertEquals(id, notFound.get("requestId").asText());
        assertEquals("WARN", notFound.get("level").asText());
    }

    @Test
    void metricsCountPingsTripRequestsAndLatencyPerOperation() throws Exception {
        send("PUT", "/drivers/d1/location", "{\"lat\":52.5160,\"lon\":13.4060}");
        send("PUT", "/drivers/d1/location", "{\"lat\":52.5161,\"lon\":13.4061}");
        JsonNode trip = JSON.readTree(send("POST", "/trips", TRIP, "Idempotency-Key", "k").body());
        send("POST", "/trips", TRIP, "Idempotency-Key", "k");
        send("POST", "/trips", "{\"riderId\":\"r2\",\"pickup\":{\"lat\":52.52,\"lon\":13.405},"
                + "\"dropoff\":{\"lat\":52.57,\"lon\":13.405}}"); // d1 is taken: unmatched
        send("POST", "/trips/" + trip.get("tripId").asText() + "/arrive", "{\"driverId\":\"d1\"}");

        HttpResponse<String> page = send("GET", "/metrics", null);
        assertEquals(200, page.statusCode());
        assertTrue(page.headers().firstValue("Content-Type").orElse("").startsWith("text/plain; version=0.0.4"));
        String text = page.body();
        for (String expected : List.of(
                "rides_location_pings_total 2\n",
                "rides_trip_requests_total{result=\"matched\"} 1\n",
                "rides_trip_requests_total{result=\"replay\"} 1\n",
                "rides_trip_requests_total{result=\"unmatched\"} 1\n",
                "rides_trip_actions_total{action=\"arrive\"} 1\n",
                "rides_drivers{status=\"RESERVED\"} 1\n",
                "rides_trips{status=\"ARRIVED\"} 1\n",
                "rides_trips{status=\"REQUESTED\"} 1\n",
                "rides_request_latency_seconds_count{op=\"ping\"} 2\n",
                "rides_request_latency_seconds_count{op=\"request_trip\"} 3\n",
                "rides_http_responses_total{op=\"request_trip\",code=\"2xx\"} 3\n",
                "# TYPE rides_request_latency_seconds histogram\n")) {
            assertTrue(text.contains(expected), "missing " + expected.trim() + " in\n" + text);
        }
    }

    @Test
    void aKeyReusedForAnotherRouteIsRefused() throws Exception {
        assertEquals(201, send("POST", "/trips", TRIP, "Idempotency-Key", "k-1").statusCode());
        HttpResponse<String> reused = send("POST", "/trips", TRIP.replace("52.57", "52.50"), "Idempotency-Key", "k-1");
        assertEquals(422, reused.statusCode());
        assertEquals("this Idempotency-Key was used for another pickup or dropoff",
                JSON.readTree(reused.body()).get("error").asText());
        assertEquals(1, rides.trips().size());
    }

    @Test
    void aBugInAHandlerIsAnsweredWith500AndLogged() throws Exception {
        server.metrics().gauge("rides_broken", "Fails when it is read", (DoubleSupplier) () -> {
            throw new UnsupportedOperationException("a bug");
        });
        HttpResponse<String> failed = send("GET", "/metrics", null, "X-Request-Id", "bug-1");
        assertEquals(500, failed.statusCode());
        assertEquals("internal error", JSON.readTree(failed.body()).get("error").asText(), "no details to the client");
        JsonNode line = JSON.readTree(log.get(0));
        assertEquals("bug-1", line.get("requestId").asText());
        assertEquals("ERROR", line.get("level").asText());
        assertEquals("java.lang.UnsupportedOperationException: a bug", line.get("error").asText());
        assertEquals(200, send("GET", "/geohash?lat=1&lon=1", null).statusCode(), "the server goes on");
    }
}
