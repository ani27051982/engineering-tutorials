package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tutorials.ridesharing.RideService;
import com.tutorials.ridesharing.http.RideHttpServer;
import com.tutorials.ridesharing.support.ManualClock;
import java.io.InputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The ride API over real HTTP (com.sun.net.httpserver on 127.0.0.1).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PICKUP = "{\"lat\":52.52,\"lon\":13.405}";
    private static final String DROPOFF = "{\"lat\":52.57,\"lon\":13.405}";

    private final HttpClient client = HttpClient.newBuilder()
            .proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final ManualClock clock = new ManualClock(Instant.parse("2026-05-01T08:00:00Z"));
    private RideHttpServer server;
    private String base;

    /** Response status and parsed body. */
    private record Reply(int status, JsonNode body) {
    }

    @BeforeEach
    void start() throws Exception {
        server = new RideHttpServer(0, new RideService(clock));
        server.start();
        base = "http://127.0.0.1:" + server.port();
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    private Reply send(String method, String path, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(10))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json")
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), JSON.readTree(response.body()));
    }

    @Test
    void requestRideThenDriveItToTheEnd() throws Exception {
        Reply ping = send("PUT", "/drivers/d1/location", "{\"lat\":52.5160,\"lon\":13.4060}");
        assertEquals(200, ping.status());
        assertEquals("u33dc0", ping.body().get("cell").asText());
        send("PUT", "/drivers/d2/location", "{\"lat\":52.5204,\"lon\":13.4055}");

        Reply nearby = send("GET", "/drivers/nearby?lat=52.52&lon=13.405&k=2", null);
        assertEquals("d2", nearby.body().get("drivers").get(0).get("driverId").asText());
        assertEquals(55, nearby.body().get("drivers").get(0).get("distanceMetres").asLong());

        Reply quote = send("POST", "/quotes", "{\"pickup\":" + PICKUP + ",\"dropoff\":" + DROPOFF + "}");
        assertEquals(1_650, quote.body().get("totalCents").asLong());

        Reply created = send("POST", "/trips", "{\"riderId\":\"r1\",\"pickup\":" + PICKUP + ",\"dropoff\":" + DROPOFF + "}");
        assertEquals(201, created.status());
        assertEquals("MATCHED", created.body().get("status").asText());
        assertEquals("d2", created.body().get("driverId").asText());
        assertEquals(10, created.body().get("etaSeconds").asLong());
        String trip = created.body().get("tripId").asText();

        assertEquals(403, send("POST", "/trips/" + trip + "/arrive", "{\"driverId\":\"d1\"}").status());
        Reply early = send("POST", "/trips/" + trip + "/start", "{\"driverId\":\"d2\"}");
        assertEquals(409, early.status());
        assertEquals("MATCHED", early.body().get("status").asText());
        assertEquals(200, send("POST", "/trips/" + trip + "/arrive", "{\"driverId\":\"d2\"}").status());
        assertEquals(200, send("POST", "/trips/" + trip + "/start", "{\"driverId\":\"d2\"}").status());
        assertEquals(409, send("DELETE", "/drivers/d2", null).status(), "cannot go offline mid-trip");
        Reply done = send("POST", "/trips/" + trip + "/complete", "{\"driverId\":\"d2\"}");
        assertEquals("COMPLETED", done.body().get("status").asText());
        assertEquals(5, done.body().get("history").size());
        assertEquals(409, send("POST", "/trips/" + trip + "/complete", "{\"driverId\":\"d2\"}").status());
        assertEquals("AVAILABLE", send("GET", "/drivers/d2", null).body().get("status").asText());
    }

    @Test
    void declineCancelSurgeAndGeohashEndpoints() throws Exception {
        send("PUT", "/drivers/d1/location", "{\"lat\":52.5160,\"lon\":13.4060}");
        send("PUT", "/drivers/d2/location", "{\"lat\":52.5204,\"lon\":13.4055}");
        String body = "{\"riderId\":\"r1\",\"pickup\":" + PICKUP + ",\"dropoff\":" + DROPOFF + "}";
        String trip = send("POST", "/trips", body).body().get("tripId").asText();
        Reply declined = send("POST", "/trips/" + trip + "/decline", "{\"driverId\":\"d2\"}");
        assertEquals("d1", declined.body().get("driverId").asText());
        assertEquals("d2", declined.body().get("declinedBy").get(0).asText());
        Reply cancelled = send("POST", "/trips/" + trip + "/cancel", "{\"reason\":\"too slow\"}");
        assertEquals("CANCELLED", cancelled.body().get("status").asText());
        assertEquals("AVAILABLE", send("GET", "/drivers/d1", null).body().get("status").asText());

        Reply surge = send("GET", "/surge/u33dc", null);
        assertEquals(1, surge.body().get("demand").asLong());
        assertEquals(2, surge.body().get("supply").asLong());
        assertEquals(100, surge.body().get("surgePercent").asLong());

        Reply cell = send("GET", "/geohash?lat=52.52&lon=13.405&precision=6", null);
        assertEquals("u33dc0", cell.body().get("geohash").asText());
        assertEquals("u33dc1", cell.body().get("neighbours").get("n").asText());
        assertEquals(610, cell.body().get("heightMetres").asLong());
    }

    @Test
    void badInputUnknownIdsAndUnknownRoutes() throws Exception {
        assertEquals(400, send("PUT", "/drivers/d1/location", "{\"lat\":95,\"lon\":0}").status());
        assertEquals(400, send("PUT", "/drivers/d1/location", "{\"lat\":\"x\",\"lon\":0}").status());
        assertEquals(400, send("POST", "/trips", "{\"pickup\":" + PICKUP + ",\"dropoff\":" + DROPOFF + "}").status());
        assertEquals(400, send("POST", "/quotes", "{\"pickup\":" + PICKUP + "}").status());
        assertEquals(400, send("GET", "/surge/u33d", null).status(), "surge zones are precision 5");
        assertEquals(400, send("GET", "/geohash?lat=1&lon=1&precision=13", null).status());
        assertEquals(404, send("GET", "/trips/trip-9", null).status());
        assertEquals(404, send("GET", "/drivers/ghost", null).status());
        assertEquals(404, send("GET", "/nothing", null).status());
        Reply bad = send("POST", "/trips", "{not json");
        assertEquals(400, bad.status());
        assertTrue(bad.body().get("error").asText().length() > 0);
    }

    @Test
    void oversizedOddAndOverflowingInputIsRefused() throws Exception {
        String trip = "{\"riderId\":\"%s\",\"pickup\":" + PICKUP + ",\"dropoff\":" + DROPOFF + "}";
        Reply big = send("POST", "/trips", trip.formatted("r".repeat(100_000)));
        assertEquals(413, big.status());
        assertEquals("the body must be at most 65536 bytes", big.body().get("error").asText());
        assertEquals(400, send("POST", "/trips", trip.formatted("r".repeat(129))).status());
        assertEquals(201, send("POST", "/trips", trip.formatted("r".repeat(128))).status());
        assertEquals(400, send("POST", "/trips/trip-1/cancel", "{\"reason\":\"" + "x".repeat(129) + "\"}").status());
        for (String id : List.of("", "%20", "nearby", "d".repeat(129))) {
            assertEquals(400, send("PUT", "/drivers/" + id + "/location", PICKUP).status(), "driver id '" + id + "'");
        }
        // 2^32 + 6 and 2^32 + 1: cast to int they would be 6 and 1.
        assertEquals(400, send("GET", "/geohash?lat=1&lon=1&precision=4294967302", null).status());
        assertEquals(400, send("GET", "/drivers/nearby?lat=1&lon=1&k=4294967297", null).status());
    }

    /**
     * Trailing slashes were once cut with the regular expression {@code /+$}, which takes
     * quadratic time on a run of slashes in the middle: this path held a request thread for more
     * than 20 s. The client here waits 10 s at most.
     */
    @Test
    void aPathFullOfSlashesIsAnsweredAtOnce() throws Exception {
        assertEquals(404, send("GET", "/a" + "/".repeat(60_000) + "x", null).status());
        assertEquals(200, send("GET", "/geohash///?lat=1&lon=1", null).status(), "trailing slashes are still cut");
        assertEquals(404, send("GET", "/", null).status());
    }

    /**
     * Eight clients announce a body and send none, so they hold all eight request threads. The
     * server closes them after 10 s, and the ninth client gets its answer.
     */
    @Test
    void clientsThatNeverSendTheirBodyDoNotBlockEverybodyElse() throws Exception {
        List<Socket> stalled = new ArrayList<>();
        try {
            for (int i = 0; i < 8; i++) {
                Socket s = new Socket("127.0.0.1", server.port());
                stalled.add(s);
                s.getOutputStream().write("POST /quotes HTTP/1.1\r\nHost: x\r\nContent-Length: 10\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII));
            }
            HttpRequest ask = HttpRequest.newBuilder(URI.create(base + "/geohash?lat=1&lon=1"))
                    .timeout(Duration.ofSeconds(60)).build();
            assertEquals(200, client.send(ask, HttpResponse.BodyHandlers.ofString()).statusCode());
            for (Socket s : stalled) {
                s.setSoTimeout(60_000);
                try (InputStream in = s.getInputStream()) {
                    assertEquals(-1, in.read(), "closed by the server");
                }
            }
        } finally {
            for (Socket s : stalled) {
                s.close();
            }
        }
    }
}
