package support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A tiny stand-in for the external pricing service, built on the JDK's own HTTP server.
 *
 * <p>Integration tests start it on a random port and point {@code catalog.pricing.base-url} at it
 * with {@code @DynamicPropertySource}, so the application makes a <em>real</em> HTTP call to a
 * separate server, with no network access and no mocking inside the application.
 * Rules: {@code GET /prices/{isbn}} returns 10.00 + the last two digits as cents in EUR;
 * ISBNs ending in 0 return 404. {@link #behave(Behaviour)} makes the server fail instead.
 *
 * @author Animesh Kumar Dubey
 */
public final class FakePricingServer implements AutoCloseable {

    private final HttpServer server;
    private final AtomicInteger requests = new AtomicInteger();
    private volatile Behaviour behaviour = Behaviour.HEALTHY;

    /** Exchanges left open on purpose; {@link #close()} closes them. */
    private final Queue<HttpExchange> stalled = new ConcurrentLinkedQueue<>();

    /** How the server treats every request. */
    public enum Behaviour {
        /** Prices and 404s, as described above. */
        HEALTHY,
        /** 503 without a body. */
        UNAVAILABLE,
        /** 400 without a body. */
        REFUSES,
        /** 200 without a body. */
        EMPTY,
        /** Takes the request and never answers. */
        SILENT,
        /** Sends a 200 and the first bytes of the body, never the rest. */
        STALLS_IN_THE_BODY
    }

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

    private void handle(HttpExchange exchange) throws IOException {
        requests.incrementAndGet();
        String isbn = exchange.getRequestURI().getPath().substring("/prices/".length());
        switch (behaviour) {
            case HEALTHY -> {
                if (isbn.endsWith("0")) {
                    send(exchange, 404, "");
                } else {
                    String cents = isbn.substring(isbn.length() - 2);
                    send(exchange, 200, "{\"isbn\":\"" + isbn + "\",\"amount\":10." + cents + ",\"currency\":\"EUR\"}");
                }
            }
            case UNAVAILABLE -> send(exchange, 503, "");
            case REFUSES -> send(exchange, 400, "");
            case EMPTY -> send(exchange, 200, "");
            // Returning keeps the connection open without blocking the server's only thread.
            case SILENT -> stalled.add(exchange);
            case STALLS_IN_THE_BODY -> {
                stalled.add(exchange);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, 1000);
                exchange.getResponseBody().write("{\"isbn\":".getBytes(StandardCharsets.UTF_8));
                exchange.getResponseBody().flush();
            }
        }
    }

    /** Writes a complete answer. */
    private static void send(HttpExchange exchange, int status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        if (body.length > 0) {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
        }
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    /**
     * @param next what every request gets from now on
     */
    public void behave(Behaviour next) {
        behaviour = next;
    }

    /** @return e.g. {@code http://127.0.0.1:54321} */
    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** @return number of requests received so far */
    public int requestCount() {
        return requests.get();
    }

    /** Drops the stalled connections and stops the server immediately. */
    @Override
    public void close() {
        stalled.forEach(HttpExchange::close);
        server.stop(0);
    }
}
