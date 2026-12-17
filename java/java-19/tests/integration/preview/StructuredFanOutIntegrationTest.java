package integration.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import com.tutorials.java19.preview.recordpatterns.RecordPatterns;
import com.tutorials.java19.preview.recordpatterns.RecordPatterns.Point;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import jdk.incubator.concurrent.StructuredTaskScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration test: structured concurrency (JEP 428) fans out two HTTP calls to a local server,
 * the answers are combined into a record, and record patterns (JEP 405) take that record apart.
 * Loopback only, port 0. Needs JDK 19 with the enable-preview and add-modules flags (CI only).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class StructuredFanOutIntegrationTest {

    private HttpServer server;
    private HttpClient client;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/x", exchange -> reply(exchange, 200, "3"));
        server.createContext("/y", exchange -> reply(exchange, 200, "4"));
        server.createContext("/broken", exchange -> reply(exchange, 500, "boom"));
        server.createContext("/slow", exchange -> {
            try {
                Thread.sleep(Duration.ofSeconds(10));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            reply(exchange, 200, "too late");
        });
        server.start();
        client = HttpClient.newHttpClient();
    }

    private static void reply(com.sun.net.httpserver.HttpExchange exchange, int status, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    /** GETs one path and parses an int; a non-200 answer is an exception. */
    private int fetchInt(String path) throws IOException, InterruptedException {
        URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
        HttpResponse<String> r = client.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) {
            throw new IOException(path + " answered " + r.statusCode());
        }
        return Integer.parseInt(r.body());
    }

    /** Fetches x and y concurrently and builds a Point, failing fast if either call fails. */
    private Point fetchPoint(String xPath, String yPath) throws InterruptedException, ExecutionException {
        try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
            Future<Integer> x = scope.fork(() -> fetchInt(xPath));
            Future<Integer> y = scope.fork(() -> fetchInt(yPath));
            scope.join();
            scope.throwIfFailed();
            return new Point(x.resultNow(), y.resultNow());
        }
    }

    @Test
    void fanOutResultsFlowIntoRecordPatterns() throws Exception {
        Point p = fetchPoint("/x", "/y");
        assertEquals(7, RecordPatterns.sumIfPoint(p));
        assertEquals("first quadrant", RecordPatterns.quadrant(p));
    }

    @Test
    void oneFailedCallCancelsTheSlowSiblingAndFailsFast() {
        long start = System.nanoTime();
        ExecutionException e = assertThrows(ExecutionException.class, () -> fetchPoint("/broken", "/slow"));
        Duration took = Duration.ofNanos(System.nanoTime() - start);
        assertTrue(e.getCause() instanceof IOException);
        assertEquals("/broken answered 500", e.getCause().getMessage());
        // The /slow call would take 10 s; the scope interrupted it as soon as /broken failed.
        assertTrue(took.compareTo(Duration.ofSeconds(5)) < 0, "took " + took);
    }
}
