package support;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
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
 * (to exercise {@code @Retryable}). ISBNs ending in 0 are unknown (404).
 *
 * @author Animesh Kumar Dubey
 */
public final class FakePricingServer implements AutoCloseable {

    private final HttpServer server;
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicInteger failuresLeft = new AtomicInteger();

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
        if (failuresLeft.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0) {
            send(exchange, 503, "");
        } else if (!"2.0".equals(version)) {
            send(exchange, 400, "{\"error\":\"API-Version 2.0 required, got " + version + "\"}");
        } else if (isbn.endsWith("0")) {
            send(exchange, 404, "");
        } else {
            String cents = isbn.substring(isbn.length() - 2);
            send(exchange, 200, "{\"isbn\":\"" + isbn + "\",\"amount\":10." + cents + ",\"currency\":\"EUR\"}");
        }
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

    /** Clears counters and pending failures. */
    public void reset() {
        requests.set(0);
        failuresLeft.set(0);
    }

    /** Stops the server immediately. */
    @Override
    public void close() {
        server.stop(0);
    }
}
