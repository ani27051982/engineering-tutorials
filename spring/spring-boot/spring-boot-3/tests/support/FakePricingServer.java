package support;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A tiny stand-in for the external pricing service, built on the JDK's own HTTP server.
 *
 * <p>Integration tests start it on a random port and point {@code catalog.pricing.base-url} at it
 * with {@code @DynamicPropertySource}, so the application makes a <em>real</em> HTTP call to a
 * separate server, with no network access and no mocking inside the application.
 * Rules: {@code GET /prices/{isbn}} returns 10.00 + the last two digits as cents in EUR;
 * ISBNs ending in 0 return 404.
 *
 * @author Animesh Kumar Dubey
 */
public final class FakePricingServer implements AutoCloseable {

    private final HttpServer server;
    private final AtomicInteger requests = new AtomicInteger();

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
            http.createContext("/prices/", exchange -> {
                fake.requests.incrementAndGet();
                String isbn = exchange.getRequestURI().getPath().substring("/prices/".length());
                byte[] body;
                int status;
                if (isbn.endsWith("0")) {
                    status = 404;
                    body = new byte[0];
                } else {
                    status = 200;
                    String cents = isbn.substring(isbn.length() - 2);
                    body = ("{\"isbn\":\"" + isbn + "\",\"amount\":10." + cents + ",\"currency\":\"EUR\"}")
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                }
                exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            http.start();
            return fake;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** @return e.g. {@code http://127.0.0.1:54321} */
    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** @return number of requests received so far */
    public int requestCount() {
        return requests.get();
    }

    /** Stops the server immediately. */
    @Override
    public void close() {
        server.stop(0);
    }
}
