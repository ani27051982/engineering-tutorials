package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.parking.ParkingApplication;
import com.tutorials.parking.http.Json;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * The HTTP API on a free port. Every test uses its own plates and idempotency keys and
 * clears its payment faults afterwards, so the tests do not depend on their order.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HttpApiTest {

    private ParkingApplication.Running app;
    private String base;
    private final List<String> logs = new CopyOnWriteArrayList<>();
    private final AtomicInteger keys = new AtomicInteger();
    private final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5)).build();

    @BeforeAll
    void start() throws Exception {
        app = ParkingApplication.start(0, ParkingApplication.demoConfig(), logs::add);
        base = "http://127.0.0.1:" + app.server().port();
    }

    @AfterAll
    void stop() {
        app.stop();
    }

    @AfterEach
    void clearFaults() throws Exception {
        call("DELETE", "/admin/faults", null, null, null);
    }

    private HttpResponse<String> call(String method, String path, String body, String idemKey, String requestId)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(15));
        if (idemKey != null) {
            b.header("Idempotency-Key", idemKey);
        }
        if (requestId != null) {
            b.header("X-Request-Id", requestId);
        }
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static Map<String, Object> json(HttpResponse<String> r) {
        return Json.parseObject(r.body());
    }

    private String key(String what) {
        return "it-" + what + "-" + keys.incrementAndGet();
    }

    private String enter(String site, String plate, String extra) throws Exception {
        HttpResponse<String> r = call("POST", "/sites/" + site + "/entries",
                "{\"gateId\":\"E1\",\"plate\":\"" + plate + "\"" + extra + "}", key("entry"), null);
        assertEquals(201, r.statusCode(), r.body());
        return (String) json(r).get("ticketId");
    }

    private static boolean eventually(java.util.function.BooleanSupplier check) throws InterruptedException {
        long deadline = System.nanoTime() + 60_000_000_000L; // only a machine that hangs needs this long
        while (System.nanoTime() < deadline) {
            if (check.getAsBoolean()) {
                return true;
            }
            Thread.sleep(5);
        }
        return check.getAsBoolean();
    }

    private void advance(long seconds) throws Exception {
        assertEquals(200, call("POST", "/admin/clock", "{\"advanceSeconds\":" + seconds + "}", null, null).statusCode());
    }

    @Test
    void healthUnknownRoutesWrongMethodsAndBadBodies() throws Exception {
        assertEquals(200, call("GET", "/health", null, null, null).statusCode());
        assertEquals(404, call("GET", "/nope", null, null, null).statusCode());
        assertEquals(404, call("GET", "/tickets/T-does-not-exist", null, null, null).statusCode());
        assertEquals(404, call("POST", "/sites/nowhere/entries", "{\"plate\":\"NO1\"}", key("x"), null).statusCode());
        assertEquals(405, call("GET", "/sites/s1/entries", null, null, null).statusCode());
        assertEquals(400, call("POST", "/sites/s1/entries", "not json", key("x"), null).statusCode());
        assertEquals(400, call("POST", "/sites/s1/entries", "{\"plate\":\"B1\",\"vehicleType\":\"tank\"}", key("x"), null)
                .statusCode());
    }

    @Test
    void entryEchoesTheRequestIdLogsItAndAResendIsReplayed() throws Exception {
        String body = "{\"gateId\":\"E2\",\"plate\":\"IT-RID-1\"}";
        String k = key("rid");
        HttpResponse<String> first = call("POST", "/sites/s1/entries", body, k, "it-req-0001");
        assertEquals(201, first.statusCode(), first.body());
        assertEquals("it-req-0001", first.headers().firstValue("X-Request-Id").orElse(""));
        // The server writes the log line after the response is flushed, so give it a moment.
        assertTrue(eventually(() -> logs.stream().anyMatch(l -> l.contains("\"requestId\":\"it-req-0001\"")
                && l.contains("\"route\":\"POST /sites/{site}/entries\"") && l.contains("\"status\":201"))),
                "log line");
        HttpResponse<String> again = call("POST", "/sites/s1/entries", body, k, null);
        assertEquals(201, again.statusCode());
        assertEquals("true", again.headers().firstValue("Idempotent-Replayed").orElse(""));
        assertEquals(json(first).get("ticketId"), json(again).get("ticketId"));
        assertEquals(json(first).get("spot"), json(again).get("spot"));
        HttpResponse<String> reused = call("POST", "/sites/s1/entries", "{\"gateId\":\"E2\",\"plate\":\"OTHER\"}", k, null);
        assertEquals(422, reused.statusCode());
        HttpResponse<String> generated = call("GET", "/health", null, null, null);
        assertTrue(generated.headers().firstValue("X-Request-Id").orElse("").startsWith("req-"));
    }

    @Test
    void exitNeedsAKeyChargesOnceAndASecondExitIsRefused() throws Exception {
        String id = enter("s2", "IT-EXIT-1", "");
        advance(3_600);
        String body = "{\"gateId\":\"X1\",\"ticketId\":\"" + id + "\"}";
        assertEquals(400, call("POST", "/sites/s2/exits", body, null, null).statusCode());
        HttpResponse<String> quote = call("GET", "/tickets/" + id + "/quote", null, null, null);
        long due = ((Number) json(quote).get("dueMinor")).longValue();
        assertTrue(due > 0, quote.body());
        String k = key("exit");
        HttpResponse<String> exit = call("POST", "/sites/s2/exits", body, k, null);
        assertEquals(200, exit.statusCode(), exit.body());
        assertEquals(due, ((Number) json(exit).get("chargedMinor")).longValue());
        HttpResponse<String> resend = call("POST", "/sites/s2/exits", body, k, null);
        assertEquals("true", resend.headers().firstValue("Idempotent-Replayed").orElse(""));
        HttpResponse<String> other = call("POST", "/sites/s2/exits", "{\"gateId\":\"X2\",\"ticketId\":\"" + id + "\"}",
                key("exit"), null);
        assertEquals(409, other.statusCode());
        assertEquals("ALREADY_EXITED", json(other).get("error"));
        assertEquals("EXITED", json(call("GET", "/tickets/" + id, null, null, null)).get("state"));
        HttpResponse<String> wrongSite = call("POST", "/sites/s1/exits", body, key("exit"), null);
        assertEquals(404, wrongSite.statusCode());
    }

    @Test
    void providerDownGives503WithRetryAfterAndTheSameKeyLaterSucceeds() throws Exception {
        String id = enter("s3", "IT-DOWN-1", "");
        advance(3_600);
        call("POST", "/admin/faults", "{\"down\":true}", null, null);
        String body = "{\"gateId\":\"X1\",\"ticketId\":\"" + id + "\"}";
        String k = key("down");
        HttpResponse<String> r = call("POST", "/sites/s3/exits", body, k, null);
        assertEquals(503, r.statusCode(), r.body());
        assertEquals("1", r.headers().firstValue("Retry-After").orElse(""));
        call("DELETE", "/admin/faults", null, null, null);
        HttpResponse<String> retry = call("POST", "/sites/s3/exits", body, k, null);
        assertEquals(200, retry.statusCode(), retry.body());
        assertTrue(((Number) json(retry).get("chargedMinor")).longValue() > 0);
    }

    @Test
    void timeoutAfterChargeIsResolvedByTheProviderKeyAndChargesOnce() throws Exception {
        String id = enter("s1", "IT-TIMEOUT-1", "");
        advance(3_600);
        long before = ((Number) json(call("GET", "/admin/audit", null, null, null)).get("charges")).longValue();
        call("POST", "/admin/faults", "{\"timeoutAfterCharge\":1.0}", null, null);
        HttpResponse<String> r = call("POST", "/sites/s1/exits", "{\"gateId\":\"X1\",\"ticketId\":\"" + id + "\"}",
                key("timeout"), null);
        call("DELETE", "/admin/faults", null, null, null);
        Map<String, Object> audit = json(call("GET", "/admin/audit", null, null, null));
        assertEquals(200, r.statusCode(), r.body());
        assertEquals(before + 1, ((Number) audit.get("charges")).longValue());
        assertEquals(0L, ((Number) audit.get("doubleCharges")).longValue());
    }

    @Test
    void payStationThenExitWithinGraceChargesNothingMore() throws Exception {
        String id = enter("s2", "IT-PAY-1", "");
        advance(5_400);
        HttpResponse<String> pay = call("POST", "/tickets/" + id + "/payments", "{}", key("pay"), null);
        assertEquals(200, pay.statusCode(), pay.body());
        assertEquals("PAID", json(pay).get("result"));
        advance(300);
        HttpResponse<String> exit = call("POST", "/sites/s2/exits", "{\"gateId\":\"X1\",\"ticketId\":\"" + id + "\"}",
                key("exit"), null);
        assertEquals(200, exit.statusCode(), exit.body());
        assertEquals(0L, ((Number) json(exit).get("chargedMinor")).longValue());
    }

    @Test
    void boardsSitesSearchReservationsAndSensorsAnswer() throws Exception {
        HttpResponse<String> boards = call("GET", "/sites/s1/boards", null, null, null);
        assertEquals(200, boards.statusCode());
        assertTrue(boards.body().contains("\"floor\":0"), boards.body());
        HttpResponse<String> sites = call("GET", "/sites", null, null, null);
        assertTrue(sites.body().contains("\"partition\""), sites.body());
        HttpResponse<String> search = call("GET", "/search?lat=52.0&lon=5.0&type=ev&limit=2", null, null, null);
        assertEquals(200, search.statusCode());
        assertTrue(String.valueOf(json(search).get("consistency")).startsWith("eventual"));
        assertEquals(400, call("GET", "/search?lat=52&lon=5&limit=99", null, null, null).statusCode());
        HttpResponse<String> res = call("POST", "/sites/s3/reservations",
                "{\"spotType\":\"ev\",\"startInSeconds\":7200}", null, null);
        assertEquals(201, res.statusCode(), res.body());
        String rid = (String) json(res).get("reservationId");
        assertNotNull(rid);
        assertEquals(200, call("GET", "/reservations/" + rid, null, null, null).statusCode());
        assertEquals(404, call("GET", "/reservations/R-none", null, null, null).statusCode());
        HttpResponse<String> sensor = call("POST", "/sites/s3/sensors", "{\"spot\":\"F1-C-40\",\"occupied\":true}",
                null, null);
        assertEquals(200, sensor.statusCode(), sensor.body());
        assertEquals("F1-C-40", json(sensor).get("spot"));
        assertNotNull(json(sensor).get("action"));
        assertEquals(400, call("POST", "/sites/s3/sensors", "{\"spot\":\"F9-Z-99\",\"occupied\":true}", null, null)
                .statusCode());
    }

    @Test
    void metricsExposeEntriesGaugesAndHistograms() throws Exception {
        enter("s1", "IT-MET-1", ",\"vehicleType\":\"motorcycle\"");
        HttpResponse<String> m = call("GET", "/metrics", null, null, null);
        assertEquals(200, m.statusCode());
        String text = m.body();
        assertTrue(text.contains("# TYPE parking_entries_total counter"), "entries counter");
        assertTrue(text.contains("parking_spots{"), "per floor gauge");
        assertTrue(text.contains("parking_gate_operation_seconds_bucket{"), "gate histogram");
        assertTrue(text.contains("http_requests_total{route=\"POST /sites/{site}/entries\",status=\"201\"}"), "route");
        assertTrue(text.contains("parking_occupancy_ratio{"), "occupancy gauge");
    }

    @Test
    void anExitWithoutATicketIdAndAQuoteWithImpossibleEnergyAreBadRequests() throws Exception {
        for (String body : List.of("{}", "", "{\"gateId\":\"X1\"}", "{\"ticketId\":null}")) {
            HttpResponse<String> r = call("POST", "/sites/s1/exits", body, key("noticket"), null);
            assertEquals(400, r.statusCode(), body + " -> " + r.body());
            assertEquals("BAD_REQUEST", json(r).get("error"));
        }
        String id = enter("s1", "IT-KWH-1", "");
        for (String kwh : List.of("Infinity", "NaN", "-5", "1e10")) {
            assertEquals(400, call("GET", "/tickets/" + id + "/quote?kWh=" + kwh, null, null, null).statusCode(), kwh);
        }
        assertEquals(200, call("GET", "/tickets/" + id + "/quote?kWh=7.5", null, null, null).statusCode());
    }

    @Test
    void aPathOfManySlashesIsAnsweredAtOnce() throws Exception {
        // The old pattern tried every slash as a start: 60,000 took ten seconds of CPU, twice as many four times that.
        String path = "/x" + "/".repeat(300_000) + "y";
        assertEquals(404, call("GET", path, null, null, null).statusCode(), "within the 15 s of the client, not in minutes");
        assertEquals(200, call("GET", "/health///", null, null, null).statusCode(), "slashes at the end still do not matter");
    }

    private long series(String metric) throws Exception {
        return call("GET", "/metrics", null, null, null).body().lines().filter(l -> l.startsWith(metric)).count();
    }

    @Test
    void unknownPathsAndGatesShareOneMetricSeries() throws Exception {
        call("GET", "/scan/first", null, null, null);
        enter("s2", "IT-GATE-FIRST", ",\"vehicleType\":\"motorcycle\"");
        call("POST", "/sites/s2/entries", "{\"gateId\":\"Z\",\"plate\":\"IT-GATE-FIRST\"}", key("gate"), null);
        // the server counts a request just after it answers it, so wait for the first ones
        assertTrue(eventually(() -> {
            try {
                return series("http_requests_total{route=\"other\",status=\"404\"}") == 1;
            } catch (Exception e) {
                return false;
            }
        }));
        long routes = series("http_request_seconds_count{");
        long gates = series("parking_entries_total{");
        for (int i = 0; i < 300; i++) {
            assertEquals(404, call("GET", "/scan/" + i + "/x" + i, null, null, null).statusCode());
        }
        for (int i = 0; i < 20; i++) {
            assertEquals(409, call("POST", "/sites/s2/entries", "{\"gateId\":\"Z" + i + "\",\"plate\":\"IT-GATE-FIRST\"}",
                    key("gate"), null).statusCode());
        }
        assertTrue(series("http_request_seconds_count{") <= routes + 1, "300 unknown paths are one route");
        assertEquals(gates, series("parking_entries_total{"), "20 unknown gates are one gate");
    }
}
