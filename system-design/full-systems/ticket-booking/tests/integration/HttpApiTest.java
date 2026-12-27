// Author: Animesh Kumar Dubey
package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.tickets.TicketApplication;
import com.tutorials.tickets.catalog.SeatDef;
import com.tutorials.tickets.flash.LoadShedder;
import com.tutorials.tickets.http.Json;
import com.tutorials.tickets.inventory.HoldService;
import com.tutorials.tickets.service.TicketPlatform;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The HTTP API on a free port, driven in real time. A fresh service per test, so fault
 * injection in one test does not disturb the others.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpApiTest {

    private TicketApplication.Running app;
    private String base;
    private final List<String> logs = new CopyOnWriteArrayList<>();
    private final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5)).build();

    @BeforeEach
    void start() throws Exception {
        app = TicketApplication.start(0, new TicketPlatform.Settings(), logs::add);
        base = "http://127.0.0.1:" + app.server().port();
    }

    @AfterEach
    void stop() {
        app.stop();
    }

    private HttpResponse<String> call(String method, String path, String body, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(15));
        for (int i = 0; i + 1 < headers.length; i += 2) {
            b.header(headers[i], headers[i + 1]);
        }
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static Map<String, Object> json(HttpResponse<String> r) {
        return Json.parseObject(r.body());
    }

    private HttpResponse<String> hold(String user, String show, String seats, String... headers) throws Exception {
        return call("POST", "/holds", "{\"userId\":\"" + user + "\",\"showId\":\"" + show + "\",\"seats\":" + seats + "}",
                headers);
    }

    private HttpResponse<String> book(String user, String show, String token, String key) throws Exception {
        return call("POST", "/bookings",
                "{\"userId\":\"" + user + "\",\"showId\":\"" + show + "\",\"holdToken\":\"" + token + "\"}",
                "Idempotency-Key", key);
    }

    private interface Condition {
        boolean holds() throws Exception;
    }

    /** Waits for something that happens in the background; how long it takes does not matter. */
    private static void await(String what, Condition c) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!c.holds()) {
            assertTrue(System.nanoTime() < end, "waited 60 s for: " + what);
            Thread.sleep(10);
        }
    }

    /** A scrape that has this line: a request is counted just after its answer has gone out. */
    private String scrapeWith(String line) throws Exception {
        String[] last = new String[1];
        await(line, () -> {
            last[0] = call("GET", "/metrics", null).body();
            return last[0].lines().anyMatch(line::equals);
        });
        return last[0];
    }

    @Test
    void healthCatalogueAndSeatMap() throws Exception {
        assertEquals(200, call("GET", "/health", null).statusCode());
        assertTrue(call("GET", "/cities", null).body().contains("MUM"));
        HttpResponse<String> shows = call("GET", "/shows?city=MUM", null);
        assertEquals(200, shows.statusCode());
        assertTrue(shows.body().contains("shw-mum-1") && shows.body().contains("shw-concert"));
        assertEquals(400, call("GET", "/shows?city=XYZ", null).statusCode());
        assertEquals(404, call("GET", "/shows/nope", null).statusCode());

        Map<String, Object> map = json(call("GET", "/shows/shw-mum-1/seats", null));
        @SuppressWarnings("unchecked")
        Map<String, Object> counts = (Map<String, Object>) map.get("counts");
        assertEquals(168L, counts.get("free"));
        long version = (Long) map.get("version");

        assertEquals(201, hold("u1", "shw-mum-1", "[\"E7\",\"E8\"]").statusCode());
        Map<String, Object> delta = json(call("GET", "/shows/shw-mum-1/seats?since=" + version, null));
        assertEquals(List.of(List.of(version + 1, "E7", "H"), List.of(version + 2, "E8", "H")), delta.get("changes"));
        assertEquals(400, call("GET", "/shows/shw-mum-1/seats?since=abc", null).statusCode());
    }

    @Test
    void holdBookReplayCancelAndScanAtTheGate() throws Exception {
        HttpResponse<String> h = hold("ana", "shw-mum-1", "[\"E7\",\"E8\"]");
        assertEquals(201, h.statusCode());
        String token = (String) json(h).get("holdToken");
        assertEquals(409, hold("ben", "shw-mum-1", "[\"E8\",\"E9\"]").statusCode(), "E8 is held by ana");
        assertEquals(422, hold("ben", "shw-mum-1", "[\"E10\"]").statusCode(), "E9 would be stranded");

        assertEquals(400, call("POST", "/bookings",
                "{\"userId\":\"ana\",\"showId\":\"shw-mum-1\",\"holdToken\":\"" + token + "\"}").statusCode(),
                "Idempotency-Key is required");
        HttpResponse<String> b = book("ana", "shw-mum-1", token, "ana-key-1");
        assertEquals(201, b.statusCode(), b.body());
        Map<String, Object> booking = json(b);
        assertEquals("CONFIRMED", booking.get("status"));
        List<?> tickets = (List<?>) booking.get("tickets");
        assertEquals(2, tickets.size());

        HttpResponse<String> again = book("ana", "shw-mum-1", token, "ana-key-1");
        assertEquals(200, again.statusCode());
        assertEquals("true", again.headers().firstValue("Idempotent-Replayed").orElse(""));
        assertEquals(booking.get("bookingId"), json(again).get("bookingId"));

        String qr = (String) ((Map<?, ?>) tickets.get(0)).get("qr");
        String scan = "{\"showId\":\"shw-mum-1\",\"gateId\":\"g1\",\"qr\":\"" + qr + "\"}";
        assertEquals("ADMIT", json(call("POST", "/gate/verify", scan)).get("verdict"));
        assertEquals("ALREADY_SCANNED", json(call("POST", "/gate/verify", scan)).get("verdict"));
        String other = "{\"showId\":\"shw-mum-2\",\"gateId\":\"g1\",\"qr\":\"" + qr + "\"}";
        assertEquals("WRONG_SHOW", json(call("POST", "/gate/verify", other)).get("verdict"));

        String id = (String) booking.get("bookingId");
        assertEquals(200, call("POST", "/bookings/" + id + "/cancel", null, "X-Hold-Token", token).statusCode());
        assertEquals("REFUNDED", json(call("GET", "/bookings/" + id, null, "X-Hold-Token", token)).get("status"));
        Map<String, Object> report = json(call("POST", "/gate/sync", "{\"showId\":\"shw-mum-1\"}"));
        assertEquals(Map.of("g1", List.of("bk-1-E7")), report.get("revokedInside"), "went in, then cancelled");
        String second = "{\"showId\":\"shw-mum-1\",\"gateId\":\"g2\",\"qr\":\""
                + ((Map<?, ?>) tickets.get(1)).get("qr") + "\"}";
        assertEquals("REVOKED", json(call("POST", "/gate/verify", second)).get("verdict"));

        Map<String, Object> audit = json(call("GET", "/audit", null));
        assertEquals(true, audit.get("ok"));
        assertEquals(0L, audit.get("seatsSoldTwice"));
    }

    @Test
    void cancelledSeatsAreSoldAgainAndOnlyTheNewTicketOpensTheGate() throws Exception {
        String ana = (String) json(hold("ana", "shw-mum-1", "[\"E7\",\"E8\"]")).get("holdToken");
        Map<String, Object> old = json(book("ana", "shw-mum-1", ana, "k1"));
        Map<String, Object> map = json(call("GET", "/shows/shw-mum-1/seats", null));
        long version = (Long) map.get("version");
        String gates = "{\"showId\":\"shw-mum-1\"}";
        scan(old, 0, "g1"); // the gate is there, and goes offline after the sync below
        HttpResponse<String> first = call("POST", "/bookings/bk-1/cancel", null, "X-Hold-Token", ana);
        assertEquals(200, first.statusCode(), first.body());
        HttpResponse<String> again = call("POST", "/bookings/bk-1/cancel", null, "X-Hold-Token", ana);
        assertEquals(200, again.statusCode());
        assertEquals(json(first), json(again), "a repeat gets the same answer");

        Map<String, Object> delta = json(call("GET", "/shows/shw-mum-1/seats?since=" + version, null));
        assertEquals(List.of(List.of(version + 1, "E7", "F"), List.of(version + 2, "E8", "F")), delta.get("changes"));
        await("the cached map shows the seats", () -> ((Map<?, ?>) json(call("GET", "/shows/shw-mum-1/seats", null))
                .get("counts")).get("free").equals(168L));
        assertEquals(0L, json(call("GET", "/shows/shw-mum-1", null)).get("sold"));

        HttpResponse<String> h = hold("ben", "shw-mum-1", "[\"E7\",\"E8\"]");
        assertEquals(201, h.statusCode(), h.body());
        HttpResponse<String> b = book("ben", "shw-mum-1", (String) json(h).get("holdToken"), "k1");
        assertEquals(201, b.statusCode(), b.body());
        assertEquals("ADMIT", scan(json(b), 1, "g1"), "even before the gate has synced");
        assertEquals("ADMIT", scan(old, 1, "g1"), "which is why the gates have to");
        assertEquals(Map.of("g1", List.of("bk-1-E7", "bk-1-E8")),
                json(call("POST", "/gate/sync", gates)).get("revokedInside"));
        for (String gate : List.of("g1", "g2")) {
            assertEquals("REVOKED", scan(old, 0, gate));
            assertEquals("REVOKED", scan(old, 1, gate));
        }
        assertEquals("ADMIT", scan(json(b), 0, "g1"));
        assertEquals("REFUNDED", json(book("ana", "shw-mum-1", ana, "k1")).get("status"), "a resend buys nothing");
        call("POST", "/gate/sync", gates);
        HttpResponse<String> used = call("POST", "/bookings/bk-2/cancel", null, "X-Hold-Token",
                (String) json(h).get("holdToken"));
        assertEquals(409, used.statusCode(), "a ticket that opened the gate is not refunded");

        Map<String, Object> audit = json(call("GET", "/audit", null));
        assertEquals(true, audit.get("ok"), audit.toString());
        assertEquals(2L, audit.get("seatsSold"));
        assertEquals(0L, audit.get("seatsStuck"));
        String scrape = scrapeWith("tickets_bookings_total{event=\"seats_freed\"} 2");
        for (String line : List.of("tickets_seats_sold 2", "tickets_seats_stuck 0", "tickets_seats_sold_twice 0",
                "tickets_bookings_total{event=\"cancelled\"} 1", "tickets_payments_total{result=\"refunds\"} 1")) {
            assertTrue(scrape.lines().anyMatch(line::equals), "missing: " + line);
        }
    }

    private String scan(Map<String, Object> booking, int ticket, String gate) throws Exception {
        String qr = (String) ((Map<?, ?>) ((List<?>) booking.get("tickets")).get(ticket)).get("qr");
        return (String) json(call("POST", "/gate/verify", "{\"showId\":\"" + booking.get("showId")
                + "\",\"gateId\":\"" + gate + "\",\"qr\":\"" + qr + "\"}")).get("verdict");
    }

    @Test
    void aSoldOutShowOpensAgainWhenABookingIsCancelled() throws Exception {
        String show = "shw-concert";
        String ana = (String) json(hold("ana", show, "[\"S001-R01-1\",\"S001-R01-2\",\"S001-R01-3\",\"S001-R01-4\","
                + "\"S001-R01-5\"]", "X-Admission-Token", admission("ana"))).get("holdToken");
        assertEquals(201, book("ana", show, ana, "k1").statusCode());
        HoldService holds = app.platform().holds();
        List<SeatDef> seats = app.platform().catalog().screenOf(show).seats();
        for (int i = 5; i < seats.size(); i += 5) { // everybody else, straight at the hold service
            List<String> five = seats.subList(i, i + 5).stream().map(SeatDef::id).toList();
            String token = holds.hold(show, five, "p" + i, app.platform().nowMicros()).token();
            holds.confirm(show, five, token, "other-" + i, "p" + i, app.platform().nowMicros());
        }
        assertEquals(202, call("POST", "/waiting-room/shw-concert/join", "{\"userId\":\"fan\"}").statusCode());
        String status = "/waiting-room/shw-concert/status?userId=fan";
        await("sold out", () -> "SOLD_OUT".equals(json(call("GET", status, null)).get("state")));

        assertEquals(200, call("POST", "/bookings/bk-1/cancel", null, "X-Hold-Token", ana).statusCode());
        HttpResponse<String> h = hold("fan", show, "[\"S001-R01-1\",\"S001-R01-2\"]", "X-Admission-Token",
                admission("fan"));
        assertEquals(201, h.statusCode(), h.body());
        assertEquals(201, book("fan", show, (String) json(h).get("holdToken"), "k2").statusCode());
    }

    /** Joins the concert's waiting room and waits to be let in. */
    private String admission(String user) throws Exception {
        assertEquals(202, call("POST", "/waiting-room/shw-concert/join", "{\"userId\":\"" + user + "\"}").statusCode());
        String[] token = new String[1];
        await(user + " is admitted", () -> {
            token[0] = (String) json(call("GET", "/waiting-room/shw-concert/status?userId=" + user, null))
                    .get("admissionToken");
            return token[0] != null;
        });
        return token[0];
    }

    @Test
    void aBookingIsReadAndCancelledOnlyWithItsHoldToken() throws Exception {
        String ana = (String) json(hold("ana", "shw-mum-1", "[\"E7\",\"E8\"]")).get("holdToken");
        String id = (String) json(book("ana", "shw-mum-1", ana, "k1")).get("bookingId");
        String ben = (String) json(hold("ben", "shw-mum-1", "[\"C7\",\"C8\"]")).get("holdToken");
        for (String[] stranger : new String[][] {{}, {"X-Hold-Token", ben}, {"X-Hold-Token", ""}}) {
            HttpResponse<String> read = call("GET", "/bookings/" + id, null, stranger);
            assertEquals(404, read.statusCode(), read.body());
            assertFalse(read.body().contains("qr"), read.body());
            assertEquals(404, call("POST", "/bookings/" + id + "/cancel", null, stranger).statusCode());
        }
        assertEquals(call("GET", "/bookings/bk-99", null, "X-Hold-Token", ana).body().replace("bk-99", "X"),
                call("GET", "/bookings/" + id, null).body().replace(id, "X"), "an id cannot be probed");
        assertEquals(422, book("ana", "shw-mum-1", ben, "k1").statusCode(), "nor by guessing the Idempotency-Key");
        assertEquals("CONFIRMED",
                json(call("GET", "/bookings/" + id, null, "X-Hold-Token", ana)).get("status"), "nothing was cancelled");
        call("DELETE", "/holds/" + ben + "?showId=shw-mum-1", null);
        scrapeWith("tickets_http_requests_total{route=\"DELETE /holds/{id}\",status=\"200\"} 1");
        assertTrue(logs.stream().noneMatch(l -> l.contains(ben) || l.contains(ana)), "tokens stay out of the log");
    }

    @Test
    void oneAccountGetsAtMostSixSeatsOfAShow() throws Exception {
        assertEquals(400, hold("ana", "shw-mum-1", "[\"A5\",\"A6\",\"A7\",\"A8\",\"A9\",\"A10\",\"A11\"]").statusCode());
        assertEquals(201, hold("ana", "shw-mum-1", "[\"A5\",\"A6\",\"A7\",\"A8\"]").statusCode());
        assertEquals(429, hold("ana", "shw-mum-1", "[\"B5\",\"B6\",\"B7\"]").statusCode());
        assertEquals(201, hold("ana", "shw-mum-1", "[\"B5\",\"B6\"]").statusCode());
    }

    @Test
    void unknownPathsShareOneMetricSeries() throws Exception {
        for (int i = 0; i < 300; i++) {
            assertEquals(404, call(i % 2 == 0 ? "GET" : "M" + i, "/wp-" + i + "/x", null).statusCode());
        }
        assertEquals(404, call("GET", "/" + "a/".repeat(5_000) + "b", null).statusCode());
        String scrape = scrapeWith("tickets_http_requests_total{route=\"other\",status=\"404\"} 301");
        assertEquals(1, scrape.lines().filter(l -> l.startsWith("tickets_http_requests_total{")
                && !l.contains("GET /metrics")).count(), scrape);
        assertFalse(scrape.contains("wp-"), "no label is made of a path the client chose");
    }

    @Test
    void aPathOfManySlashesIsAnsweredAtOnce() throws Exception {
        // the old pattern tried every slash as a start: 300,000 of them kept a thread busy for minutes
        String path = "/x" + "/".repeat(300_000) + "y";
        assertEquals(404, call("GET", path, null).statusCode());
    }

    @Test
    void browsingIsShedFirstWhileCheckoutGoesOn() throws Exception {
        // Forty holds are stuck in the hold node (its listener waits), so forty requests are in flight.
        CountDownLatch release = new CountDownLatch(1);
        app.platform().holds().addListener((show, seat, status, version, now) -> {
            if (show.equals("shw-mum-1")) {
                try {
                    release.await(60, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        String other = null;
        for (int i = 2; other == null; i++) { // a show on another hold node
            String show = "shw-mum-" + i;
            if (!app.platform().router().nodeFor(show).equals(app.platform().router().nodeFor("shw-mum-1"))) {
                other = show;
            }
        }
        List<CompletableFuture<HttpResponse<String>>> stuck = new ArrayList<>();
        try {
            for (int i = 0; i < 40; i++) {
                stuck.add(http.sendAsync(HttpRequest.newBuilder(URI.create(base + "/holds"))
                        .POST(HttpRequest.BodyPublishers.ofString("{\"userId\":\"w" + i
                                + "\",\"showId\":\"shw-mum-1\",\"seats\":[\"E7\",\"E8\"]}")).build(),
                        HttpResponse.BodyHandlers.ofString()));
            }
            await("40 requests in flight", () -> app.platform().inFlight().get() == 40);
            HttpResponse<String> browse = call("GET", "/cities", null);
            assertEquals(503, browse.statusCode(), "browsing is shed from 32 on");
            assertEquals("1", browse.headers().firstValue("Retry-After").orElse(""));
            assertEquals(202, call("POST", "/waiting-room/shw-concert/join", "{\"userId\":\"fan\"}").statusCode(),
                    "the waiting room from 51 on");
            assertEquals(201, hold("ana", other, "[\"E7\",\"E8\"]").statusCode(), "checkout from 64 on");
            assertEquals(1, app.platform().shedder().shed(LoadShedder.Priority.BROWSE));
        } finally {
            release.countDown();
        }
        int held = 0;
        for (CompletableFuture<HttpResponse<String>> f : stuck) {
            held += f.get(60, TimeUnit.SECONDS).statusCode() == 201 ? 1 : 0;
        }
        assertEquals(1, held);
        await("the load is gone", () -> app.platform().inFlight().get() == 0);
        assertEquals(200, call("GET", "/cities", null).statusCode());
    }

    @Test
    void aBodyOverTheLimitIsRefused() throws Exception {
        String body = "{\"userId\":\"" + "a".repeat(64 * 1024) + "\"}";
        assertEquals(413, call("POST", "/holds", body).statusCode());
        assertEquals(200, call("GET", "/health", null).statusCode());
    }

    @Test
    void aRequestThatNeverArrivesCompletelyIsCutOff() throws Exception {
        try (Socket slow = new Socket("127.0.0.1", app.server().port())) {
            slow.setSoTimeout(60_000);
            slow.getOutputStream().write("POST /holds HTTP/1.1\r\nHost: x\r\nContent-Length: 10\r\n\r\n{"
                    .getBytes(StandardCharsets.US_ASCII));
            slow.getOutputStream().flush();
            int end;
            try {
                end = slow.getInputStream().read();
            } catch (SocketTimeoutException e) {
                throw new AssertionError("the server waits for the rest of the body for ever", e);
            } catch (SocketException reset) {
                end = -1; // closed as well
            }
            assertEquals(-1, end, "closed without an answer");
        }
    }

    @Test
    void anUnexpectedErrorAnswers500AndIsLogged() throws Exception {
        app.platform().holds().addListener((show, seat, status, version, now) -> {
            throw new UnsupportedOperationException("the change feed is broken");
        });
        HttpResponse<String> r = hold("ana", "shw-mum-1", "[\"E7\",\"E8\"]", "X-Request-Id", "req-broken");
        assertEquals(500, r.statusCode());
        assertEquals("internal error", json(r).get("error"), "the reason is for the log, not for the client");
        await("the log line", () -> logs.stream().anyMatch(l -> l.contains("req-broken")
                && l.contains("\"status\":500") && l.contains("the change feed is broken")));
        assertEquals(200, call("GET", "/health", null).statusCode());
    }

    @Test
    void rateLimitBucketsOfIdleAccountsAreForgotten() throws Exception {
        for (int i = 0; i < 50; i++) {
            hold("visitor-" + i, "shw-mum-1", "[\"Z9\"]");
        }
        await("no bucket is left", () -> app.platform().limitedUsers() == 0);
    }

    @Test
    void releasedHoldFreesTheSeats() throws Exception {
        String token = (String) json(hold("ana", "shw-mum-2", "[\"A1\",\"A2\"]")).get("holdToken");
        assertEquals(409, hold("ben", "shw-mum-2", "[\"A1\",\"A2\"]").statusCode());
        assertEquals(200, call("DELETE", "/holds/" + token + "?showId=shw-mum-2", null).statusCode());
        assertEquals(404, call("DELETE", "/holds/" + token + "?showId=shw-mum-2", null).statusCode());
        assertEquals(201, hold("ben", "shw-mum-2", "[\"A1\",\"A2\"]").statusCode());
    }

    @Test
    void declinedCardAndTimedOutPaymentEndCleanly() throws Exception {
        call("POST", "/faults", "{\"paymentDecline\":1.0}");
        String token = (String) json(hold("ana", "shw-mum-1", "[\"C3\",\"C4\"]")).get("holdToken");
        HttpResponse<String> b = book("ana", "shw-mum-1", token, "k-declined");
        assertEquals(402, b.statusCode(), b.body());
        assertEquals("PAYMENT_DECLINED", json(b).get("status"));
        assertEquals(400, call("POST", "/faults", "{\"paymentDecline\":2}").statusCode());

        call("POST", "/faults", "{\"paymentDecline\":0,\"paymentTimeout\":0.5}");
        for (int i = 0; i < 6; i++) {
            String seat = "G" + (3 + 2 * i);
            String seat2 = "G" + (4 + 2 * i);
            HttpResponse<String> h = hold("u" + i, "shw-mum-4", "[\"" + seat + "\",\"" + seat2 + "\"]");
            assertEquals(201, h.statusCode(), h.body());
            HttpResponse<String> r = book("u" + i, "shw-mum-4", (String) json(h).get("holdToken"), "k-" + i);
            assertTrue(List.of(201, 502).contains(r.statusCode()), r.body());
        }
        Map<String, Object> audit = json(call("GET", "/audit", null));
        assertEquals(true, audit.get("ok"), audit.toString());
        assertEquals(0L, audit.get("chargedTwice"));
    }

    @Test
    void theHotShowNeedsAnAdmissionTokenFromTheWaitingRoom() throws Exception {
        Map<String, Object> map = json(call("GET", "/shows/shw-concert/seats", null));
        String first = (String) ((Map<?, ?>) ((List<?>) map.get("rows")).get(0)).get("firstSeat");
        assertEquals("S001-R01-1", first);
        assertEquals(403, hold("fan", "shw-concert", "[\"S001-R01-1\",\"S001-R01-2\"]").statusCode());
        assertEquals(404, call("POST", "/waiting-room/shw-mum-1/join", "{\"userId\":\"fan\"}").statusCode());

        HttpResponse<String> join = call("POST", "/waiting-room/shw-concert/join", "{\"userId\":\"fan\"}");
        assertEquals(202, join.statusCode());
        await("the room admits within a few ticks", () -> json(call("GET",
                "/waiting-room/shw-concert/status?userId=fan", null)).get("admissionToken") != null);
        String admission = (String) json(call("GET", "/waiting-room/shw-concert/status?userId=fan", null))
                .get("admissionToken");
        HttpResponse<String> h = hold("fan", "shw-concert", "[\"S001-R01-1\",\"S001-R01-2\"]",
                "X-Admission-Token", admission);
        assertEquals(201, h.statusCode(), h.body());
        assertEquals(403, hold("other", "shw-concert", "[\"S001-R01-3\",\"S001-R01-4\"]",
                "X-Admission-Token", admission).statusCode(), "a token is bound to its user");
    }

    @Test
    void aCrashedHoldNodeAnswers503UntilItRestarts() throws Exception {
        String node = (String) json(call("GET", "/shows/shw-mum-5", null)).get("holdNode");
        assertTrue(((Map<?, ?>) json(call("GET", "/nodes", null)).get("up")).containsKey(node));
        assertEquals(200, call("POST", "/nodes/" + node + "/crash", null).statusCode());
        assertEquals(503, hold("ana", "shw-mum-5", "[\"A1\",\"A2\"]").statusCode());
        assertEquals(200, call("POST", "/nodes/" + node + "/restart", null).statusCode());
        assertEquals(201, hold("ana", "shw-mum-5", "[\"A1\",\"A2\"]").statusCode());
        assertEquals(404, call("POST", "/nodes/nope/crash", null).statusCode());
    }

    @Test
    void perUserRateLimitAnswers429WithRetryAfter() throws Exception {
        stop();
        TicketPlatform.Settings s = new TicketPlatform.Settings();
        s.userRatePerSec = 0.001; // no refill during the test, however slow the machine is
        app = TicketApplication.start(0, s, logs::add);
        base = "http://127.0.0.1:" + app.server().port();
        assertEquals(201, hold("owner", "shw-mum-2", "[\"B1\",\"B2\"]").statusCode());
        int limited = 0;
        String retryAfter = null;
        for (int i = 0; i < 20; i++) {
            HttpResponse<String> r = hold("eager", "shw-mum-2", "[\"B1\",\"B2\"]");
            if (r.statusCode() == 429) {
                limited++;
                retryAfter = r.headers().firstValue("Retry-After").orElse(null);
            } else {
                assertEquals(409, r.statusCode());
            }
        }
        assertEquals(10, limited, "a burst of 10, then nothing");
        assertEquals("1", retryAfter);
    }

    @Test
    void requestIdsLogsAndMetrics() throws Exception {
        HttpResponse<String> h = hold("ana", "shw-mum-1", "[\"E7\",\"E8\"]", "X-Request-Id", "req-abc-1");
        assertEquals("req-abc-1", h.headers().firstValue("X-Request-Id").orElse(""));
        HttpResponse<String> generated = call("GET", "/health", null);
        assertFalse(generated.headers().firstValue("X-Request-Id").orElse("").isEmpty());
        book("ana", "shw-mum-1", (String) json(h).get("holdToken"), "k-metrics");
        scrapeWith("tickets_http_request_seconds_count{route=\"POST /bookings\"} 1");

        boolean found = false;
        for (String line : logs) {
            Map<String, Object> l = Json.parseObject(line);
            assertNotNull(l.get("requestId"), line);
            if ("req-abc-1".equals(l.get("requestId"))) {
                found = true;
                assertEquals("POST /holds", l.get("route"));
                assertEquals(201L, l.get("status"));
            }
        }
        assertTrue(found, "the hold request was logged with its request id");

        HttpResponse<String> m = call("GET", "/metrics", null);
        assertEquals(200, m.statusCode());
        assertTrue(m.headers().firstValue("Content-Type").orElse("").startsWith("text/plain"));
        String scrape = m.body();
        for (String expected : List.of(
                "tickets_http_requests_total{route=\"POST /holds\",status=\"201\"} 1",
                "tickets_bookings_total{event=\"ended_confirmed\"} 1",
                "tickets_seats_sold 2",
                "tickets_seats_sold_twice 0",
                "tickets_paid_without_tickets 0",
                "tickets_http_request_seconds_count{route=\"POST /bookings\"} 1")) {
            assertTrue(scrape.lines().anyMatch(expected::equals), "missing: " + expected);
        }
        assertTrue(scrape.contains("tickets_http_request_quantile_seconds{route=\"POST /holds\",quantile=\"0.99\"}"), scrape);
    }
}
