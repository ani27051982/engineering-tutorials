package com.tutorials.payments.loadtest;

import com.tutorials.payments.PaymentService;
import com.tutorials.payments.checkout.CheckoutSystem;
import com.tutorials.payments.checkout.OrderStatus;
import com.tutorials.payments.http.Json;
import com.tutorials.payments.http.PaymentHttpServer;
import com.tutorials.payments.metrics.LatencyHistogram;
import com.tutorials.payments.metrics.Metrics;
import com.tutorials.payments.payment.Accounts;
import com.tutorials.payments.payment.FeeSchedule;
import com.tutorials.payments.payment.RetryPolicy;
import com.tutorials.payments.psp.ChargeStatus;
import com.tutorials.payments.psp.FakePaymentProvider;
import com.tutorials.payments.routing.RoutedPsp;
import com.tutorials.payments.routing.SimulatedPsp;
import com.tutorials.payments.webhook.WebhookSigner;
import com.tutorials.payments.webhook.WebhookVerifier;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A short load run against the real HTTP server ({@link CheckoutSystem#demo} behind
 * {@link PaymentHttpServer}) on a free port. N client threads send new checkouts (70%,
 * half of them for the hot merchant {@code m_hot}), retries of their last checkout with
 * the same order id (10%, as a client does after a lost response) and reads of it (20%).
 *
 * <p>Speed depends on the machine and is only printed. Correctness is checked: no errors;
 * every order ends confirmed or cancelled with exactly one email; a retry returns the same
 * order; no payment is charged at more than one provider or more than once; the ledger
 * balances; after a roll-up the hot merchant's balance equals its captures minus fees;
 * and the server's {@code /metrics} agree with the client's counts.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpLoadRun {

    /**
     * Outcome of a run.
     *
     * @param requests       requests sent (final checks excluded)
     * @param checkouts      new checkouts
     * @param retries        retried checkouts (same order id)
     * @param reads          reads of an order
     * @param errors         unexpected answers or exceptions
     * @param seconds        wall-clock duration
     * @param requestsPerSec requests per second
     * @param p50Ms          median latency seen by the clients
     * @param p95Ms          95th percentile
     * @param p99Ms          99th percentile
     * @param problems       failed correctness checks (empty when all is well)
     */
    public record Result(int requests, int checkouts, int retries, int reads, int errors, double seconds,
                         double requestsPerSec, double p50Ms, double p95Ms, double p99Ms, List<String> problems) {
    }

    private HttpLoadRun() {
    }

    /**
     * Runs the load.
     *
     * @param clients  concurrent client threads
     * @param requests total requests
     * @return the outcome
     * @throws Exception if the server cannot start
     */
    public static Result run(int clients, int requests) throws Exception {
        Clock clock = Clock.systemUTC();
        FakePaymentProvider fake = new FakePaymentProvider(clock, new WebhookSigner("whsec_load"));
        PaymentService service = new PaymentService(clock, fake, d -> { }, RetryPolicy.DEFAULT, FeeSchedule.DEFAULT,
                new WebhookVerifier(List.of("whsec_load"), clock, WebhookVerifier.DEFAULT_TOLERANCE));
        CheckoutSystem system = CheckoutSystem.demo(clock);
        PaymentHttpServer server = new PaymentHttpServer(0, service, fake, clock, system, new Metrics(), line -> { });
        server.start();
        String base = "http://127.0.0.1:" + server.port();
        HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(5)).build();
        ExecutorService pool = Executors.newFixedThreadPool(clients);
        LatencyHistogram latency = new LatencyHistogram(requests + 16);
        Map<String, Long> placed = new ConcurrentHashMap<>();
        Map<String, String> merchantOf = new ConcurrentHashMap<>();
        AtomicInteger checkouts = new AtomicInteger();
        AtomicInteger retries = new AtomicInteger();
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger();
        AtomicReference<String> firstError = new AtomicReference<>();
        List<String> problems = new ArrayList<>();
        try {
            long start = System.nanoTime();
            List<Future<?>> futures = new ArrayList<>();
            for (int c = 0; c < clients; c++) {
                int client = c;
                int share = requests / clients + (c < requests % clients ? 1 : 0);
                futures.add(pool.submit(() -> {
                    String last = null;
                    String lastBody = null;
                    String lastStatus = null;
                    for (int i = 0; i < share; i++) {
                        int kind = i % 10; // 0-6 new checkout, 7 retry, 8-9 read
                        long t0 = System.nanoTime();
                        try {
                            if (kind <= 6 || last == null) {
                                String orderId = "c" + client + "-" + i;
                                String merchant = (i % 2 == 0) ? "m_hot" : "m_" + Math.floorMod(client * 31 + i, 100);
                                long amount = 100 + Math.floorMod(client * 977L + i * 131L, 4_800);
                                String body = "{\"orderId\":\"" + orderId + "\",\"merchantId\":\"" + merchant
                                        + "\",\"amountMinor\":" + amount + ",\"currency\":\"USD\","
                                        + "\"cardToken\":\"tok_visa\"}";
                                HttpResponse<String> r = send(http, "POST", base + "/checkouts", body);
                                checkouts.incrementAndGet();
                                if (r.statusCode() != 201) {
                                    fail(errors, firstError, "checkout HTTP " + r.statusCode() + " " + r.body());
                                } else {
                                    placed.put(orderId, amount);
                                    merchantOf.put(orderId, merchant);
                                    last = orderId;
                                    lastBody = body;
                                    lastStatus = (String) Json.parseObject(r.body()).get("status");
                                }
                            } else if (kind == 7) {
                                HttpResponse<String> r = send(http, "POST", base + "/checkouts", lastBody);
                                retries.incrementAndGet();
                                if (r.statusCode() != 201) {
                                    fail(errors, firstError, "retry HTTP " + r.statusCode() + " " + r.body());
                                } else if (!lastStatus.equals(Json.parseObject(r.body()).get("status"))) {
                                    fail(errors, firstError, "retry of " + last + " changed the order");
                                }
                            } else {
                                HttpResponse<String> r = send(http, "GET", base + "/checkouts/" + last, null);
                                reads.incrementAndGet();
                                if (r.statusCode() != 200) {
                                    fail(errors, firstError, "read HTTP " + r.statusCode() + " " + r.body());
                                }
                            }
                        } catch (Exception e) {
                            fail(errors, firstError, e.toString());
                        }
                        latency.record((System.nanoTime() - t0) / 1000);
                    }
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                f.get();
            }
            double seconds = (System.nanoTime() - start) / 1e9;
            if (errors.get() > 0) {
                problems.add(errors.get() + " requests failed (first: " + firstError.get() + ")");
            }
            check(system, base, http, placed, merchantOf, checkouts.get(), retries.get(), problems);
            int total = checkouts.get() + retries.get() + reads.get();
            return new Result(total, checkouts.get(), retries.get(), reads.get(), errors.get(), seconds,
                    total / seconds, latency.percentileMicros(0.50) / 1000.0, latency.percentileMicros(0.95) / 1000.0,
                    latency.percentileMicros(0.99) / 1000.0, problems);
        } finally {
            pool.shutdownNow();
            server.stop();
        }
    }

    private static void check(CheckoutSystem system, String base, HttpClient http, Map<String, Long> placed,
                              Map<String, String> merchantOf, int checkouts, int retries, List<String> problems)
            throws Exception {
        int confirmed = 0;
        long hotExpected = 0;
        for (Map.Entry<String, Long> e : placed.entrySet()) {
            String orderId = e.getKey();
            var o = system.orders().order(orderId);
            int emails = system.notifications().sentFor(orderId).size();
            if (o.status() != OrderStatus.CONFIRMED && o.status() != OrderStatus.CANCELLED) {
                problems.add(orderId + " ended " + o.status());
                break;
            }
            if (emails != 1) {
                problems.add(orderId + " got " + emails + " emails");
                break;
            }
            int charged = 0;
            for (RoutedPsp p : system.router().providers()) {
                var c = ((SimulatedPsp) p).chargeFor("pay_" + orderId);
                if (c.isPresent() && c.get().status() == ChargeStatus.SUCCEEDED) {
                    charged++;
                }
            }
            if (charged != (o.status() == OrderStatus.CONFIRMED ? 1 : 0)) {
                problems.add(orderId + " is " + o.status() + " but charged at " + charged + " providers");
                break;
            }
            if (o.status() == OrderStatus.CONFIRMED) {
                confirmed++;
                if (merchantOf.get(orderId).equals("m_hot")) {
                    hotExpected += e.getValue() - FeeSchedule.DEFAULT.feeFor(e.getValue());
                }
            }
        }
        send(http, "POST", base + "/ledger/rollup", "");
        Map<String, Object> shards = Json.parseObject(send(http, "GET", base + "/ledger/shards", null).body());
        if (((Number) shards.get("imbalance")).longValue() != 0) {
            problems.add("ledger imbalance " + shards.get("imbalance"));
        }
        String hot = Accounts.merchantPayable("m_hot", "USD");
        if (system.ledger().exactBalance(hot) != hotExpected || system.ledger().balance(hot) != hotExpected) {
            problems.add("hot merchant owed " + system.ledger().exactBalance(hot) + " (main account "
                    + system.ledger().balance(hot) + "), expected " + hotExpected);
        }
        String scrape = send(http, "GET", base + "/metrics", null).body();
        for (String line : List.of(
                "checkout_orders{status=\"CONFIRMED\"} " + confirmed,
                "checkout_notifications_sent " + placed.size(),
                "ledger_imbalance_minor 0",
                "payments_http_requests_total{route=\"POST /checkouts\",status=\"201\"} " + (checkouts + retries))) {
            if (!scrape.contains(line + "\n")) {
                problems.add("/metrics does not report " + line);
            }
        }
    }

    private static void fail(AtomicInteger errors, AtomicReference<String> first, String what) {
        errors.incrementAndGet();
        first.compareAndSet(null, what);
    }

    private static HttpResponse<String> send(HttpClient http, String method, String url, String body)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15));
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
