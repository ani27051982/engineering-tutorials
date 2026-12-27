package com.tutorials.architectures.micro;

import com.tutorials.architectures.http.Json;
import com.tutorials.architectures.http.JsonHttpServer;
import com.tutorials.architectures.metrics.Metrics;
import com.tutorials.architectures.shared.DependencyException;
import com.tutorials.architectures.support.Backoff;
import com.tutorials.architectures.tracing.Span;
import com.tutorials.architectures.tracing.TraceContext;
import com.tutorials.architectures.tracing.Tracer;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * How one service calls another: discovery, a deadline per call, retries with jittered
 * back-off, failover to another instance, and the tracing and correlation headers.
 *
 * <p>Retry policy, and why:
 * <ul>
 *   <li>{@code UNAVAILABLE} (connection refused, 503): retried on the NEXT instance after a
 *       jittered back-off, because the request did not run (or ran on a process that is going
 *       away) and every mutating call in this lesson carries an idempotency key.</li>
 *   <li>{@code TIMEOUT} (no answer before the deadline, or 504): NOT retried. The callee may
 *       still be working; retrying a slow dependency multiplies its load exactly when it is
 *       weakest (a retry storm). The caller compensates instead.</li>
 *   <li>4xx: never retried; returned to the caller.</li>
 * </ul>
 * Every attempt is a client span; the {@code traceparent} header carries the trace to the
 * callee, and {@code X-Request-Id} carries the id of the request being handled.
 *
 * @author Animesh Kumar Dubey
 */
public final class RpcClient {

    /**
     * Client settings.
     *
     * @param timeout     deadline of one attempt
     * @param maxAttempts attempts for a retryable failure (1 = no retry)
     * @param backoff     back-off ceilings in milliseconds
     * @param seed        jitter seed
     */
    public record Options(Duration timeout, int maxAttempts, Backoff backoff, long seed) {

        /** @return 2 s deadline, 3 attempts, random back-off of up to 10 ms, then up to 20 ms (cap 100 ms) */
        public static Options defaults() {
            return new Options(Duration.ofSeconds(2), 3, new Backoff(10, 100), 7);
        }
    }

    /**
     * A 2xx or 4xx answer.
     *
     * @param status HTTP status
     * @param body   parsed JSON body (null if empty)
     */
    public record Reply(int status, Object body) {

        /** @return true for 2xx */
        public boolean ok() {
            return status / 100 == 2;
        }

        /** @return the body as an object */
        @SuppressWarnings("unchecked")
        public Map<String, Object> json() {
            return body instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        }
    }

    private final String from;
    private final ServiceRegistry registry;
    private final Tracer tracer;
    private final Metrics metrics;
    private final Options options;
    private final HttpClient http;
    private final Random jitter;
    private final Map<String, AtomicInteger> roundRobin = new ConcurrentHashMap<>();
    private final AtomicLong calls = new AtomicLong();
    private final AtomicLong attempts = new AtomicLong();

    /**
     * Creates a client.
     *
     * @param from     the calling service (metrics, spans)
     * @param registry discovery
     * @param tracer   tracer (spans and propagation)
     * @param metrics  registry for {@code rpc_client_*}
     * @param options  deadlines and retries
     */
    public RpcClient(String from, ServiceRegistry registry, Tracer tracer, Metrics metrics, Options options) {
        this.from = from;
        this.registry = registry;
        this.tracer = tracer;
        this.metrics = metrics;
        this.options = options;
        this.jitter = new Random(options.seed());
        this.http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(1)).build();
    }

    /** @return calls made (one per {@link #call}, retries not counted) */
    public long calls() {
        return calls.get();
    }

    /** @return attempts made (each a network round trip) */
    public long attempts() {
        return attempts.get();
    }

    /**
     * Calls a service.
     *
     * @param service    the service name
     * @param method     HTTP method
     * @param path       path and query
     * @param body       request body (a Map or List), or null
     * @param idempotent true if a retry is safe (the request carries an idempotency key or reads)
     * @return the 2xx or 4xx reply
     * @throws DependencyException on 5xx, timeout, connection failure or no healthy instance
     */
    public Reply call(String service, String method, String path, Object body, boolean idempotent) {
        calls.incrementAndGet();
        int max = idempotent ? options.maxAttempts() : 1;
        DependencyException last = null;
        for (int attempt = 1; attempt <= max; attempt++) {
            List<ServiceRegistry.Instance> healthy = registry.healthy(service);
            if (healthy.isEmpty()) {
                count(service, "no_instance");
                throw new DependencyException(service, DependencyException.Kind.UNAVAILABLE, "no healthy instance");
            }
            int n = roundRobin.computeIfAbsent(service, k -> new AtomicInteger()).getAndIncrement();
            ServiceRegistry.Instance target = healthy.get(Math.floorMod(n, healthy.size()));
            try {
                Reply r = once(service, target, method, path, body);
                count(service, r.ok() ? "ok" : "client_error");
                return r;
            } catch (DependencyException e) {
                last = e;
                if (e.kind() != DependencyException.Kind.UNAVAILABLE || attempt == max) {
                    count(service, e.kind() == DependencyException.Kind.TIMEOUT ? "timeout" : "unavailable");
                    throw e;
                }
                metrics.counter("rpc_client_retries_total", "RPC attempts that were retried",
                        "from", from, "to", service).inc();
                sleep(options.backoff().delay(attempt, jitterRandom()));
            }
        }
        throw last;
    }

    private synchronized Random jitterRandom() {
        return jitter;
    }

    private Reply once(String service, ServiceRegistry.Instance target, String method, String path, Object body) {
        attempts.incrementAndGet();
        TraceContext parent = tracer.current();
        TraceContext span = new TraceContext(parent == null ? tracer.newTraceId() : parent.traceId(),
                tracer.newSpanId());
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(target.baseUrl() + path))
                .timeout(options.timeout())
                .header("traceparent", span.header())
                .header("Content-Type", "application/json");
        String requestId = JsonHttpServer.currentRequestId();
        if (requestId != null) {
            b.header("X-Request-Id", requestId);
        }
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(Json.write(body)));
        long start = tracer.clock().micros();
        long t0 = System.nanoTime();
        int status = 0;
        try {
            HttpResponse<String> resp = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            status = resp.statusCode();
            Object parsed = resp.body() == null || resp.body().isBlank() ? null : Json.parse(resp.body());
            if (status == 504) {
                throw new DependencyException(service, DependencyException.Kind.TIMEOUT, message(parsed, status));
            }
            if (status >= 500) {
                throw new DependencyException(service, DependencyException.Kind.UNAVAILABLE, message(parsed, status));
            }
            return new Reply(status, parsed);
        } catch (HttpTimeoutException e) {
            throw new DependencyException(service, DependencyException.Kind.TIMEOUT,
                    "no answer from " + target.id() + " within " + options.timeout().toMillis() + " ms");
        } catch (ConnectException e) {
            throw new DependencyException(service, DependencyException.Kind.UNAVAILABLE,
                    "connection refused by " + target.id());
        } catch (IOException e) {
            throw new DependencyException(service, DependencyException.Kind.UNAVAILABLE,
                    target.id() + ": " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DependencyException(service, DependencyException.Kind.UNAVAILABLE, "interrupted");
        } catch (IllegalArgumentException e) {
            throw new DependencyException(service, DependencyException.Kind.UNAVAILABLE, "bad response: " + e.getMessage());
        } finally {
            long micros = (System.nanoTime() - t0) / 1_000;
            metrics.histogram("rpc_client_latency_seconds", "RPC latency seen by the caller",
                    "from", from, "to", service).record(micros);
            tracer.record(new Span(span.traceId(), span.spanId(), parent == null ? null : parent.spanId(), from,
                    "client", method + " " + service + pathOnly(path), start, micros, status));
        }
    }

    private static String pathOnly(String path) {
        int q = path.indexOf('?');
        return q < 0 ? path : path.substring(0, q);
    }

    private void count(String service, String result) {
        metrics.counter("rpc_client_requests_total", "RPCs by caller, callee and result",
                "from", from, "to", service, "result", result).inc();
    }

    @SuppressWarnings("unchecked")
    private static String message(Object parsed, int status) {
        if (parsed instanceof Map<?, ?> m && m.get("error") != null) {
            return status + " " + ((Map<String, Object>) m).get("error");
        }
        return "HTTP " + status;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
