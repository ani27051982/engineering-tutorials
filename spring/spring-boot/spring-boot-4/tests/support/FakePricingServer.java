package support;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * A stand-in for the external pricing service, on the JDK's built-in HTTP server.
 *
 * <p>Integration tests start it on a random port and point
 * {@code spring.http.serviceclient.pricing.base-url} at it with {@code @DynamicPropertySource}:
 * the application makes REAL HTTP calls to a separate server, without network access or mocks.
 *
 * <p>Rules: {@code GET /prices/{isbn}} returns 10.00 + the ISBN's last two digits as cents, in
 * EUR. It insists on {@code API-Version: 2.0} (400 otherwise), which proves the client's
 * version header is configured. {@link #failNextRequests(int)} makes the next requests answer 503
 * (to exercise {@code @Retryable}), {@link #emptyNextRequests(int)} makes them answer 200 without
 * a body. {@link #stallNextRequests(int)} and
 * {@link #stallBodyOfNextRequests(int)} make the next requests hang, so that the client's read
 * timeout ends them. ISBNs ending in 0 are unknown (404).
 *
 * @author Animesh Kumar Dubey
 */
public final class FakePricingServer implements AutoCloseable {

    private final HttpServer server;
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicInteger failuresLeft = new AtomicInteger();
    private final AtomicInteger emptiesLeft = new AtomicInteger();
    private final AtomicInteger stallsLeft = new AtomicInteger();
    private final AtomicInteger bodyStallsLeft = new AtomicInteger();

    /** Exchanges left open on purpose; {@link #reset()} closes them. */
    private final Queue<HttpExchange> stalled = new ConcurrentLinkedQueue<>();

    private FakePricingServer(HttpServer server) {
        this.server = server;
    }

    /**
     * Starts the server on 127.0.0.1 and a free port.
     *
     * @return the running server
     */
    public static FakePricingServer start() {
        try {
            HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            FakePricingServer fake = new FakePricingServer(http);
            http.createContext("/prices/", fake::handle);
            http.start();
            return fake;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Answers one request according to the rules in the class comment. */
    private void handle(HttpExchange exchange) throws IOException {
        requests.incrementAndGet();
        String isbn = exchange.getRequestURI().getPath().substring("/prices/".length());
        String version = exchange.getRequestHeaders().getFirst("API-Version");
        if (takeOne(stallsLeft)) {
            // No answer at all. Returning keeps the connection open without blocking a server thread.
            stalled.add(exchange);
        } else if (takeOne(bodyStallsLeft)) {
            // The status line and the first bytes arrive in time, the rest of the body never does.
            stalled.add(exchange);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, 1000);
            exchange.getResponseBody().write("{\"isbn\":".getBytes(StandardCharsets.UTF_8));
            exchange.getResponseBody().flush();
        } else if (takeOne(failuresLeft)) {
            send(exchange, 503, "");
        } else if (takeOne(emptiesLeft)) {
            send(exchange, 200, "");
        } else if (!"2.0".equals(version)) {
            send(exchange, 400, "{\"error\":\"API-Version 2.0 required, got " + version + "\"}");
        } else if (isbn.endsWith("0")) {
            send(exchange, 404, "");
        } else {
            String cents = isbn.substring(isbn.length() - 2);
            send(exchange, 200, "{\"isbn\":\"" + isbn + "\",\"amount\":10." + cents + ",\"currency\":\"EUR\"}");
        }
    }

    /** Counts one pending failure down; false when none is left. */
    private static boolean takeOne(AtomicInteger left) {
        return left.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0;
    }

    /** Writes status and (JSON) body. */
    private static void send(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 0) {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
        }
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /** @return e.g. {@code http://127.0.0.1:54321} */
    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** @return requests received so far */
    public int requestCount() {
        return requests.get();
    }

    /**
     * @param count how many of the next requests should get 503
     */
    public void failNextRequests(int count) {
        failuresLeft.set(count);
    }

    /**
     * @param count how many of the next requests should get a 200 without a body
     */
    public void emptyNextRequests(int count) {
        emptiesLeft.set(count);
    }

    /**
     * @param count how many of the next requests should get no answer at all
     */
    public void stallNextRequests(int count) {
        stallsLeft.set(count);
    }

    /**
     * @param count how many of the next requests should get a 200 whose body stops half-way
     */
    public void stallBodyOfNextRequests(int count) {
        bodyStallsLeft.set(count);
    }

    /** Clears counters and pending failures, and closes the stalled exchanges. */
    public void reset() {
        requests.set(0);
        failuresLeft.set(0);
        emptiesLeft.set(0);
        stallsLeft.set(0);
        bodyStallsLeft.set(0);
        for (HttpExchange exchange; (exchange = stalled.poll()) != null;) {
            exchange.close();
        }
    }

    /** Stops the server immediately. */
    @Override
    public void close() {
        server.stop(0);
    }
}
