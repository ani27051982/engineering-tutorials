package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tutorials.architectures.app.Shop;
import com.tutorials.architectures.http.ShopHttpServer;
import com.tutorials.architectures.metrics.Metrics;
import com.tutorials.architectures.micro.MicroservicesApp;
import com.tutorials.architectures.micro.RpcClient;
import com.tutorials.architectures.modules.orders.CheckoutResult;
import com.tutorials.architectures.modules.orders.OrderStatus;
import com.tutorials.architectures.modules.orders.SagaOptions;
import com.tutorials.architectures.modules.orders.SagaStep;
import com.tutorials.architectures.monolith.MonolithApp;
import com.tutorials.architectures.shared.DependencyException;
import com.tutorials.architectures.support.Backoff;
import com.tutorials.architectures.support.TimeSource;
import com.tutorials.architectures.support.VirtualClock;
import com.tutorials.architectures.tracing.Tracer;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The public API over real sockets (every server on port 0): the same routes answer in both
 * modes; in microservices mode each request crosses real HTTP hops between five services.
 * Heartbeats and the background loops are off, except in the tests that are about them: those
 * wait for a condition, never for a fixed time.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    /** A registry TTL that no test outlives. */
    private static final long NEVER = 3_600_000_000L;
    private final List<String> log = new CopyOnWriteArrayList<>();
    private final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5)).build();
    private Metrics metrics;
    private MonolithApp monolith;
    private MicroservicesApp micro;
    private ShopHttpServer server;
    private String base;

    @BeforeEach
    void start() throws Exception {
        metrics = new Metrics();
        TimeSource clock = TimeSource.system();
        Tracer tracer = new Tracer(clock, 9);
        monolith = new MonolithApp(10, 100);
        MicroservicesApp.Config d = MicroservicesApp.Config.defaults();
        // No heartbeats here, so the instances must not expire: with the default TTL of 3 s every test that
        // took longer on a busy machine lost all its services. The same for the 2 s RPC deadline.
        micro = new MicroservicesApp(new MicroservicesApp.Config(1, 8, deadline(30), NEVER, d.saga(), 10, 100,
                false), clock, metrics, tracer, log::add);
        Map<String, Shop> shops = new LinkedHashMap<>();
        shops.put("monolith", monolith);
        shops.put("microservices", micro);
        server = new ShopHttpServer(0, shops, "monolith", metrics, tracer, log::add);
        server.start();
        base = "http://127.0.0.1:" + server.port();
    }

    private static RpcClient.Options deadline(int seconds) {
        return new RpcClient.Options(Duration.ofSeconds(seconds), 3, new Backoff(10, 100), 7);
    }

    @AfterEach
    void stop() {
        server.stop();
        micro.close();
        monolith.close();
    }

    private HttpResponse<String> call(String method, String path, String body, String requestId) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10));
        if (requestId != null) {
            b.header("X-Request-Id", requestId);
        }
        b.header("Content-Type", "application/json");
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> call(String method, String path, String body) throws Exception {
        return call(method, path, body, null);
    }

    private JsonNode json(HttpResponse<String> r) throws Exception {
        return JSON.readTree(r.body());
    }

    private JsonNode buy(String mode, String user, String sku, int qty) throws Exception {
        assertEquals(200, call("POST", "/cart/" + user + "/items?mode=" + mode, "{\"sku\":\"" + sku + "\",\"qty\":"
                + qty + "}").statusCode());
        HttpResponse<String> r = call("POST", "/checkout?mode=" + mode, "{\"userId\":\"" + user + "\",\"checkoutId\":\""
                + user + "\"}");
        JsonNode body = json(r);
        assertEquals(body.get("outcome").asText().equals("CONFIRMED") ? 201 : r.statusCode(), r.statusCode());
        return body;
    }

    @Test
    void bothModesServeTheSamePublicApi() throws Exception {
        for (String mode : List.of("monolith", "microservices")) {
            JsonNode products = json(call("GET", "/products?limit=3&mode=" + mode, null));
            assertEquals(mode, products.get("mode").asText());
            assertEquals("sku-001", products.get("products").get(0).get("sku").asText());
            assertEquals(500, json(call("GET", "/products/sku-001?mode=" + mode, null)).get("priceCents").asLong());
            JsonNode order = buy(mode, "alice", "sku-002", 3);
            assertEquals("CONFIRMED", order.get("outcome").asText(), order.toString());
            assertEquals(1800, order.get("amountCents").asLong());
            assertEquals("CONFIRMED", json(call("GET", "/orders/ord-alice?mode=" + mode, null)).get("status").asText());
            assertEquals(97, json(call("GET", "/stock/sku-002?mode=" + mode, null)).get("available").asLong());
            assertEquals(0, json(call("GET", "/cart/alice?mode=" + mode, null)).get("lines").size());
        }
    }

    @Test
    void theMonolithCommitsOnceAndTheMicroservicesRunASaga() throws Exception {
        JsonNode mono = buy("monolith", "bob", "sku-001", 1);
        JsonNode saga = buy("microservices", "bob", "sku-001", 1);
        assertTrue(mono.get("steps").toString().contains("one commit"), mono.toString());
        assertTrue(saga.get("steps").toString().contains("saga log DONE"), saga.toString());
    }

    @Test
    void badRequestsAreRejectedTheSameWayInBothModes() throws Exception {
        for (String mode : List.of("monolith", "microservices")) {
            assertEquals(400, call("POST", "/cart/u1/items?mode=" + mode, "{\"sku\":\"sku-001\",\"qty\":0}")
                    .statusCode());
            assertEquals(404, call("POST", "/cart/u1/items?mode=" + mode, "{\"sku\":\"sku-999\",\"qty\":1}")
                    .statusCode());
            assertEquals(404, call("GET", "/orders/ord-nope?mode=" + mode, null).statusCode());
            HttpResponse<String> empty = call("POST", "/checkout?mode=" + mode, "{\"userId\":\"nobody\"}");
            assertEquals(409, empty.statusCode());
            assertEquals("EMPTY_CART", json(empty).get("outcome").asText());
        }
        assertEquals(400, call("GET", "/products?mode=serverless", null).statusCode());
        assertEquals(405, call("DELETE", "/products", null).statusCode());
    }

    @Test
    void aDeclinedCardIsA402AndTheStockComesBack() throws Exception {
        for (String mode : List.of("monolith", "microservices")) {
            HttpResponse<String> r;
            call("POST", "/cart/declined-carol/items?mode=" + mode, "{\"sku\":\"sku-003\",\"qty\":2}");
            r = call("POST", "/checkout?mode=" + mode, "{\"userId\":\"declined-carol\",\"checkoutId\":\"d1\"}");
            assertEquals(402, r.statusCode(), r.body());
            assertEquals(100, json(call("GET", "/stock/sku-003?mode=" + mode, null)).get("available").asLong());
        }
    }

    @Test
    void oneServiceDownIsAPartialOutageButTheMonolithDownIsTotal() throws Exception {
        call("POST", "/admin/stop/payments?mode=microservices", "{}");
        assertEquals(200, call("GET", "/products?mode=microservices", null).statusCode(), "browsing still works");
        call("POST", "/cart/dan/items?mode=microservices", "{\"sku\":\"sku-001\",\"qty\":1}");
        HttpResponse<String> co = call("POST", "/checkout?mode=microservices", "{\"userId\":\"dan\",\"checkoutId\":"
                + "\"x1\"}");
        assertEquals(503, co.statusCode(), co.body());
        assertEquals(100, json(call("GET", "/stock/sku-001?mode=microservices", null)).get("available").asLong(),
                "the saga released the stock it held");
        call("POST", "/admin/start/payments?mode=microservices", "{}");
        assertEquals("CONFIRMED", buy("microservices", "dan2", "sku-001", 1).get("outcome").asText());

        call("POST", "/admin/stop/process?mode=monolith", "{}");
        assertEquals(503, call("GET", "/products?mode=monolith", null).statusCode());
        assertEquals(503, call("POST", "/cart/eve/items?mode=monolith", "{\"sku\":\"sku-001\",\"qty\":1}")
                .statusCode());
        call("POST", "/admin/start/process?mode=monolith", "{}");
        assertEquals(200, call("GET", "/products?mode=monolith", null).statusCode());
    }

    @Test
    void aLostReplyIsRetriedAndTheIdempotencyKeyChargesOnce() throws Exception {
        micro.faults("payments").get(0).dropResponseNext(1);
        JsonNode r = buy("microservices", "frank", "sku-004", 1);
        assertEquals("CONFIRMED", r.get("outcome").asText(), r.toString());
        assertEquals(1, micro.psp().approvedCharges(), "two calls, one charge");
        assertTrue(metrics.scrape().contains("rpc_client_retries_total{from=\"orders\",to=\"payments\"} 1\n"));
    }

    @Test
    void scalingOnlyTheHotServiceAndSurvivingOneBadInstance() throws Exception {
        micro.addInstance("catalog");
        micro.faults("catalog").get(0).setDown(true);
        for (int i = 0; i < 6; i++) {
            assertEquals(200, call("GET", "/products?mode=microservices", null).statusCode(),
                    "the client retries the healthy instance");
        }
        assertEquals(2, micro.urls("catalog").size());
        assertEquals(1, micro.urls("payments").size());
    }

    @Test
    void theRequestIdAndTheTraceFollowTheRequestAcrossServices() throws Exception {
        call("POST", "/cart/gina/items?mode=microservices", "{\"sku\":\"sku-001\",\"qty\":1}");
        HttpResponse<String> r = call("POST", "/checkout?mode=microservices", "{\"userId\":\"gina\",\"checkoutId\":"
                + "\"g1\"}", "it-req-42");
        assertEquals("it-req-42", r.headers().firstValue("X-Request-Id").orElseThrow());
        Set<String> services = new HashSet<>();
        for (String line : log) {
            if (line.contains("\"requestId\":\"it-req-42\"")) {
                services.add(JSON.readTree(line).get("service").asText());
            }
        }
        assertEquals(Set.of("shop", "orders", "cart", "catalog", "inventory", "payments"), services);
        String traceId = r.headers().firstValue("traceparent").orElseThrow().split("-")[1];
        JsonNode spans = json(call("GET", "/traces/" + traceId, null)).get("spans");
        Set<String> traced = new HashSet<>();
        spans.forEach(s -> traced.add(s.get("service").asText()));
        assertTrue(traced.containsAll(Set.of("shop", "orders", "cart", "catalog", "inventory", "payments")),
                traced.toString());
        assertTrue(spans.size() >= 14, "a server and a client span per hop: " + spans.size());
    }

    @Test
    void metricsAreInPrometheusFormatAndCountBothModes() throws Exception {
        buy("monolith", "hal", "sku-001", 1);
        buy("microservices", "hal", "sku-001", 1);
        HttpResponse<String> r = call("GET", "/metrics", null);
        assertTrue(r.headers().firstValue("Content-Type").orElseThrow().startsWith("text/plain"));
        String text = r.body();
        assertTrue(text.contains("http_requests_total{service=\"shop\",mode=\"monolith\",route=\"/checkout\","
                + "status=\"201\"} 1\n"), text);
        assertTrue(text.contains("http_requests_total{service=\"shop\",mode=\"microservices\",route=\"/checkout\","
                + "status=\"201\"} 1\n"));
        assertTrue(text.contains("saga_checkouts_total{outcome=\"CONFIRMED\"} 1\n"));
        assertTrue(text.contains("rpc_client_requests_total{from=\"orders\",to=\"payments\",result=\"ok\"} 1\n"));
        assertTrue(text.contains("http_request_latency_quantile_seconds{service=\"payments\",route=\"/charges\","
                + "quantile=\"0.99\"}"), "every service reports its latency");
        // gauges read at scrape time
        assertTrue(text.contains("# TYPE db_commits gauge\n"));
        assertTrue(text.contains("db_commits{mode=\"monolith\",database=\"shop-db\"} "), text);
        assertTrue(text.contains("db_commits{mode=\"microservices\",database=\"orders-db\"} 7\n"),
                "seven saga log and order commits for one checkout");
        assertTrue(text.contains("orders{mode=\"microservices\",status=\"CONFIRMED\"} 1\n"));
        assertTrue(text.contains("orders{mode=\"monolith\",status=\"CONFIRMED\"} 1\n"));
        assertTrue(text.contains("processes_up{mode=\"monolith\"} 1\n"));
        call("POST", "/admin/stop/process", null);
        assertTrue(call("GET", "/metrics", null).body().contains("processes_up{mode=\"monolith\"} 0\n"));
    }

    @Test
    void oddPathsAreDecodedOnceAndAlwaysAnswered() throws Exception {
        for (String mode : List.of("monolith", "microservices")) {
            String q = "?mode=" + mode;
            assertEquals(200, call("GET", "/products/sku%2D001" + q, null).statusCode());
            for (String sku : List.of("%25", "%25zz", "sku%252D001", "a%2Fb", "%00")) {
                assertEquals(404, call("GET", "/products/" + sku + q, null).statusCode(), sku);
            }
            assertEquals("no product a+b c", json(call("GET", "/products/a+b%20c" + q, null)).get("error").asText());
            assertEquals(400, call("GET", "/cart/%25zz" + q, null).statusCode(), "not a user id");
        }
    }

    @Test
    void aPathOfManySlashesIsAnsweredAtOnce() throws Exception {
        // The old pattern tried every slash as a start, once per route: 60,000 of them kept a thread busy for minutes.
        long started = System.nanoTime();
        assertEquals(404, call("GET", "/x" + "/".repeat(60_000) + "y", null).statusCode());
        assertTrue(System.nanoTime() - started < 5_000_000_000L, "linear in the length of the path");
        assertEquals(200, call("GET", "/products//", null).statusCode(), "slashes at the end are still ignored");
    }

    @Test
    void aRequestThatNeverArrivesCompletelyIsCutOff() throws Exception {
        // 32 of them held every thread of the server for ever.
        URI address = URI.create(base);
        try (Socket slow = new Socket(address.getHost(), address.getPort())) {
            slow.setSoTimeout(60_000);
            slow.getOutputStream().write("POST /checkout HTTP/1.1\r\nHost: x\r\nContent-Length: 10\r\n\r\n{"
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
    void aCheckoutTheGatewayStoppedWaitingForIsA202AndIsStillConfirmed() throws Exception {
        MicroservicesApp.Config d = MicroservicesApp.Config.defaults();
        try (MicroservicesApp app = new MicroservicesApp(new MicroservicesApp.Config(1, 8, deadline(4), NEVER,
                d.saga(), 5, 100, false), TimeSource.system(), new Metrics(), new Tracer(TimeSource.system(), 3),
                log::add)) {
            app.addToCart("ann", "sku-001", 1);
            app.addToCart("ben", "sku-001", 1);
            app.faults("orders").get(0).setDelayMs(5_000);
            CompletableFuture<CheckoutResult> ben = CompletableFuture.supplyAsync(() -> app.checkout("ben", null));
            CheckoutResult r = app.checkout("ann", "slow");
            assertEquals(202, r.outcome().httpStatus(), r.toString());
            assertEquals("ord-slow", r.orderId());
            ExecutionException e = assertThrows(ExecutionException.class, ben::get);
            assertEquals(DependencyException.Kind.TIMEOUT, ((DependencyException) e.getCause()).kind(),
                    "without an id there is nothing to ask for");
            until(() -> app.ordersModule().order("ord-slow").map(o -> o.status() == OrderStatus.CONFIRMED)
                    .orElse(false));
        }
    }

    @Test
    void aSlowRecoveryDoesNotStopTheHeartbeats() throws Exception {
        // One thread did both: with a few stuck sagas every service fell out of the registry.
        VirtualClock clock = new VirtualClock();
        MicroservicesApp.Config d = MicroservicesApp.Config.defaults();
        RpcClient.Options patient = new RpcClient.Options(Duration.ofSeconds(60), 1, d.rpc().backoff(), 7);
        try (MicroservicesApp app = new MicroservicesApp(new MicroservicesApp.Config(1, 8, patient, 3_000_000,
                new SagaOptions(true, SagaStep.CHARGING), 5, 100, true), clock, new Metrics(), new Tracer(clock, 3),
                log::add)) {
            app.addToCart("ann", "sku-001", 1);
            assertThrows(DependencyException.class, () -> app.checkout("ann", "stuck"));
            app.faults("payments").get(0).setDelayMs(60_000);
            long before = app.rpcAttempts();
            clock.advance(2_000_000);
            until(() -> healthy(app, clock));
            clock.advance(2_000_000);
            until(() -> healthy(app, clock));
            clock.advance(2_000_000); // the saga is 6 s old now: the next recovery pass takes it
            until(() -> app.rpcAttempts() > before);
            clock.advance(2_000_000);
            until(() -> healthy(app, clock));
            assertEquals(1, app.ordersModule().backlog().sagas(), "recovery still waits for payments");
        }
    }

    private static boolean healthy(MicroservicesApp app, VirtualClock clock) {
        return app.registry().all().stream().allMatch(i -> i.lastHeartbeat() == clock.micros());
    }

    /** A condition that may fail to be read. */
    private interface Check {
        boolean ok() throws Exception;
    }

    /** Waits for a condition that a background thread brings about. */
    private static void until(Check condition) throws Exception {
        long deadline = System.nanoTime() + 30_000_000_000L;
        while (!condition.ok()) {
            assertTrue(System.nanoTime() < deadline, "not within 30 s");
            Thread.sleep(5);
        }
    }

    @Test
    void theMonolithsBackgroundJobRefundsAPaymentWithoutAnOrder() throws Exception {
        monolith.addToCart("ann", "sku-001", 1);
        monolith.orders().pay(monolith.orders().prepare("ann", "crashed"));
        assertEquals(1, monolith.psp().moneyKept());
        monolith.startReconciliation(20, log::add);
        until(() -> monolith.psp().moneyKept() == 0);
        until(() -> json(call("GET", "/orders/ord-crashed", null)).get("status").asText().equals("CANCELLED"));
    }

    @Test
    void anUnfinishedSagaShowsInTheMetricsUntilRecoveryIsDone() throws Exception {
        call("POST", "/admin/stop/payments?mode=microservices", "{}");
        call("POST", "/cart/dan/items?mode=microservices", "{\"sku\":\"sku-001\",\"qty\":1}");
        assertEquals(503, call("POST", "/checkout?mode=microservices", "{\"userId\":\"dan\",\"checkoutId\":\"x1\"}")
                .statusCode());
        String text = call("GET", "/metrics", null).body();
        assertTrue(text.contains("orders{mode=\"microservices\",status=\"CANCELLED\"} 1\n"), "looks finished: " + text);
        assertTrue(text.contains("\nunfinished_sagas{mode=\"microservices\"} 1\n"), "but its refund is still open");
        assertFalse(text.contains("\noldest_unfinished_saga_seconds{mode=\"microservices\"} 0\n"));
        call("POST", "/admin/start/payments?mode=microservices", "{}");
        assertEquals(1, micro.ordersModule().recover());
        text = call("GET", "/metrics", null).body();
        assertTrue(text.contains("\nunfinished_sagas{mode=\"microservices\"} 0\n"));
        assertTrue(text.contains("\noldest_unfinished_saga_seconds{mode=\"microservices\"} 0\n"));
    }

    @Test
    void anotherCustomersCheckoutIdIsA409InBothModes() throws Exception {
        for (String mode : List.of("monolith", "microservices")) {
            buy(mode, "ann", "sku-001", 1);
            call("POST", "/cart/ben/items?mode=" + mode, "{\"sku\":\"sku-002\",\"qty\":1}");
            HttpResponse<String> r = call("POST", "/checkout?mode=" + mode, "{\"userId\":\"ben\",\"checkoutId\":\"ann\"}");
            assertEquals(409, r.statusCode(), r.body());
            assertFalse(r.body().contains("CONFIRMED"), r.body());
        }
    }
}
