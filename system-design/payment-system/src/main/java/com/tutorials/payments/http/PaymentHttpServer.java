package com.tutorials.payments.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.tutorials.payments.PaymentService;
import com.tutorials.payments.idempotency.IdempotencyKeyReusedException;
import com.tutorials.payments.idempotency.IdempotentResult;
import com.tutorials.payments.idempotency.RequestInProgressException;
import com.tutorials.payments.ledger.LedgerTransaction;
import com.tutorials.payments.payment.IllegalPaymentTransitionException;
import com.tutorials.payments.payment.PaymentRequest;
import com.tutorials.payments.payment.PaymentView;
import com.tutorials.payments.psp.FakePaymentProvider;
import com.tutorials.payments.webhook.WebhookOutcome;
import com.tutorials.payments.webhook.WebhookVerificationException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * HTTP API for the payment service (the service around the five examples).
 *
 * <ul>
 *   <li>{@code POST /payments} with header {@code Idempotency-Key} and body
 *       {@code {"merchantId":"m1","amountMinor":2000,"currency":"USD","cardToken":"tok_visa"}};
 *       201 the first time, the same status and body with {@code Idempotent-Replayed: true}
 *       on a retry</li>
 *   <li>{@code GET /payments/{id}}</li>
 *   <li>{@code POST /payments/{id}/resolve} - ask the provider about an {@code UNKNOWN} payment</li>
 *   <li>{@code POST /payments/{id}/refunds} with {@code Idempotency-Key} and {@code {"amountMinor":500}}</li>
 *   <li>{@code GET /ledger/accounts} - balances and trial balance</li>
 *   <li>{@code GET /ledger/transactions?reference=pay_1} - journal, optionally for one payment</li>
 *   <li>{@code POST /webhooks/psp} with header {@code Psp-Signature: t=..,v1=..} and the raw event</li>
 *   <li>{@code POST /reconciliation} optional {@code {"cutoff":"2026-..Z"}} (default now)</li>
 *   <li>{@code POST /fake-psp/script} {@code {"behaviors":["TIMEOUT_AFTER_PROCESSING"]}} and
 *       {@code POST /fake-psp/webhooks} {@code {"eventId":"evt_1","chargeId":"ch_1"}} -
 *       drive the fake provider by hand (only when it is the fake)</li>
 * </ul>
 *
 * <p>Status codes: 400 bad input or a webhook that fails verification, 404 unknown id,
 * 409 the same key still in progress or a transition the state does not allow, 422 an
 * idempotency key reused with a different body.
 *
 * @author Animesh Kumar Dubey
 */
public final class PaymentHttpServer {

    /** Header carrying the client's idempotency key. */
    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    /** Header set on a replayed response. */
    public static final String REPLAYED = "Idempotent-Replayed";

    /** Header carrying the provider's webhook signature. */
    public static final String SIGNATURE = "Psp-Signature";

    private final HttpServer server;
    private final ExecutorService executor;
    private final PaymentService payments;
    private final FakePaymentProvider fakeProvider;
    private final Clock clock;

    /**
     * Creates and binds (but does not start) the server.
     *
     * @param port         TCP port on 127.0.0.1; 0 picks a free one
     * @param payments     the service to serve
     * @param fakeProvider the fake provider behind it, to expose {@code /fake-psp}; or null
     * @param clock        the clock used for the default reconciliation cutoff
     * @throws IOException if the port cannot be bound
     */
    public PaymentHttpServer(int port, PaymentService payments, FakePaymentProvider fakeProvider, Clock clock)
            throws IOException {
        this.payments = payments;
        this.fakeProvider = fakeProvider;
        this.clock = clock;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.executor = Executors.newFixedThreadPool(8);
        server.setExecutor(executor);
        server.createContext("/", this::route);
    }

    /** Starts accepting requests on a background thread pool. */
    public void start() {
        server.start();
    }

    /** Stops the server immediately and releases its threads. */
    public void stop() {
        server.stop(0);
        executor.shutdownNow();
    }

    /** @return the bound port (useful when constructed with port 0) */
    public int port() {
        return server.getAddress().getPort();
    }

    private void route(HttpExchange exchange) throws IOException {
        try (exchange) {
            String[] p = exchange.getRequestURI().getPath().replaceAll("/+$", "").split("/");
            String method = exchange.getRequestMethod();
            try {
                String head = p.length < 2 ? "" : p[1];
                switch (head) {
                    case "payments" -> payments(exchange, method, p);
                    case "ledger" -> ledger(exchange, method, p);
                    case "webhooks" -> webhooks(exchange, method, p);
                    case "reconciliation" -> reconciliation(exchange, method, p);
                    case "fake-psp" -> fakePsp(exchange, method, p);
                    default -> notFound(exchange);
                }
            } catch (IdempotencyKeyReusedException reused) {
                send(exchange, 422, error(reused.getMessage()));
            } catch (RequestInProgressException inProgress) {
                send(exchange, 409, error(inProgress.getMessage()));
            } catch (IllegalPaymentTransitionException illegal) {
                Map<String, Object> body = error(illegal.getMessage());
                body.put("status", illegal.from().name());
                send(exchange, 409, body);
            } catch (WebhookVerificationException bad) {
                Map<String, Object> body = error("webhook rejected");
                body.put("reason", bad.reason().name());
                send(exchange, 400, body);
            } catch (NoSuchElementException missing) {
                send(exchange, 404, error(missing.getMessage()));
            } catch (IllegalArgumentException bad) {
                send(exchange, 400, error(bad.getMessage()));
            }
        }
    }

    private void payments(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length == 2 && method.equals("POST")) {
            String key = idempotencyKey(ex);
            Map<String, Object> b = Json.parseObject(rawBody(ex));
            PaymentRequest request = new PaymentRequest(requireString(b, "merchantId"), requireLong(b, "amountMinor"),
                    requireString(b, "currency"), requireString(b, "cardToken"));
            sendResult(ex, 201, payments.createPayment(key, request));
        } else if (p.length == 3 && method.equals("GET")) {
            send(ex, 200, Views.payment(payments.payment(p[2]).view()));
        } else if (p.length == 4 && method.equals("POST") && p[3].equals("resolve")) {
            send(ex, 200, Views.payment(payments.resolve(p[2])));
        } else if (p.length == 4 && method.equals("POST") && p[3].equals("refunds")) {
            String key = idempotencyKey(ex);
            Map<String, Object> b = Json.parseObject(rawBody(ex));
            sendResult(ex, 201, payments.refund(key, p[2], requireLong(b, "amountMinor")));
        } else {
            notFound(ex);
        }
    }

    private void ledger(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length == 3 && method.equals("GET") && p[2].equals("accounts")) {
            send(ex, 200, Views.balances(payments.ledger()));
        } else if (p.length == 3 && method.equals("GET") && p[2].equals("transactions")) {
            String reference = query(ex).get("reference");
            List<LedgerTransaction> txs = reference == null ? payments.ledger().journal()
                    : payments.transactionsFor(reference);
            List<Object> out = new ArrayList<>();
            txs.forEach(tx -> out.add(Views.transaction(tx)));
            send(ex, 200, Map.of("transactions", out));
        } else {
            notFound(ex);
        }
    }

    private void webhooks(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length != 3 || !method.equals("POST") || !p[2].equals("psp")) {
            notFound(ex);
            return;
        }
        // Verify the bytes exactly as received: re-serialising parsed JSON changes them.
        String raw = rawBody(ex);
        WebhookOutcome outcome = payments.handleWebhook(raw, ex.getRequestHeaders().getFirst(SIGNATURE));
        send(ex, 200, Map.of("outcome", outcome.name()));
    }

    private void reconciliation(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length != 2 || !method.equals("POST")) {
            notFound(ex);
            return;
        }
        String raw = rawBody(ex);
        Instant cutoff = clock.instant();
        if (!raw.isBlank()) {
            Object c = Json.parseObject(raw).get("cutoff");
            if (c instanceof String s) {
                try {
                    cutoff = Instant.parse(s);
                } catch (DateTimeParseException e) {
                    throw new IllegalArgumentException("cutoff must be an ISO-8601 instant");
                }
            }
        }
        send(ex, 200, Views.reconciliation(payments.reconcile(cutoff)));
    }

    private void fakePsp(HttpExchange ex, String method, String[] p) throws IOException {
        if (fakeProvider == null || p.length != 3 || !method.equals("POST")) {
            notFound(ex);
            return;
        }
        Map<String, Object> b = Json.parseObject(rawBody(ex));
        if (p[2].equals("script")) {
            if (!(b.get("behaviors") instanceof List<?> list)) {
                throw new IllegalArgumentException("behaviors is required");
            }
            List<FakePaymentProvider.Behavior> behaviors = new ArrayList<>();
            for (Object o : list) {
                try {
                    behaviors.add(FakePaymentProvider.Behavior.valueOf(String.valueOf(o)));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("unknown behavior " + o);
                }
            }
            fakeProvider.script(behaviors.toArray(FakePaymentProvider.Behavior[]::new));
            send(ex, 200, Map.of("scripted", behaviors.size()));
        } else if (p[2].equals("webhooks")) {
            String[] hook = fakeProvider.webhookFor(requireString(b, "eventId"), requireString(b, "chargeId"));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("payload", hook[0]);
            out.put("signature", hook[1]);
            send(ex, 200, out);
        } else {
            notFound(ex);
        }
    }

    private static void sendResult(HttpExchange ex, int status, IdempotentResult<PaymentView> result)
            throws IOException {
        if (result.replayed()) {
            ex.getResponseHeaders().set(REPLAYED, "true");
        }
        send(ex, status, Views.payment(result.value()));
    }

    private static String idempotencyKey(HttpExchange ex) {
        String key = ex.getRequestHeaders().getFirst(IDEMPOTENCY_KEY);
        if (key == null || key.isBlank() || key.length() > 255) {
            throw new IllegalArgumentException(IDEMPOTENCY_KEY + " header (1-255 characters) is required");
        }
        return key;
    }

    private static String rawBody(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Map<String, String> query(HttpExchange ex) {
        Map<String, String> out = new LinkedHashMap<>();
        String raw = ex.getRequestURI().getRawQuery();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            String k = eq < 0 ? pair : pair.substring(0, eq);
            String v = eq < 0 ? "" : pair.substring(eq + 1);
            out.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
        return out;
    }

    private static String requireString(Map<String, Object> body, String field) {
        if (body.get(field) instanceof String value && !value.isBlank()) {
            return value;
        }
        throw new IllegalArgumentException(field + " is required");
    }

    private static long requireLong(Map<String, Object> body, String field) {
        // Money is integer minor units: 20.00 or 2e3 is refused, not rounded.
        if (body.get(field) instanceof Long value) {
            return value;
        }
        throw new IllegalArgumentException(field + " must be a whole number of minor units");
    }

    private static void notFound(HttpExchange ex) throws IOException {
        send(ex, 404, error("unknown route"));
    }

    private static void send(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = Json.write(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static Map<String, Object> error(String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        return body;
    }
}
