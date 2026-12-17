package integration.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import com.tutorials.java19.preview.patternswitch.ExpressionEvaluator;
import com.tutorials.java19.preview.patternswitch.ExpressionEvaluator.Add;
import com.tutorials.java19.preview.patternswitch.ExpressionEvaluator.Const;
import com.tutorials.java19.preview.patternswitch.ExpressionEvaluator.Mul;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration test: a JDK {@link HttpServer} whose handlers run on virtual threads (JEP 425),
 * evaluating expressions with the pattern-matching switch (JEP 427). Many slow requests are
 * served at once because each handler gets its own cheap thread. Loopback only, port 0.
 * Needs JDK 19 with the enable-preview flag, so it only runs in CI.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class VirtualThreadHttpIntegrationTest {

    private HttpServer server;
    private ExecutorService handlers;
    private final AtomicInteger virtualHandlerCalls = new AtomicInteger();

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        // One new virtual thread per exchange: the handler may block without starving the server.
        handlers = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(handlers);
        server.createContext("/eval", exchange -> {
            if (Thread.currentThread().isVirtual()) {
                virtualHandlerCalls.incrementAndGet();
            }
            try {
                Thread.sleep(Duration.ofMillis(200)); // a pretend slow back end
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            // Query "n" -> evaluate n * 2 + 1 with the sealed expression tree.
            int n = Integer.parseInt(exchange.getRequestURI().getQuery().substring(2));
            int value = ExpressionEvaluator.eval(new Add(new Mul(new Const(n), new Const(2)), new Const(1)));
            byte[] body = Integer.toString(value).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
        handlers.close(); // ExecutorService.close (Java 19): waits for running handlers
    }

    @Test
    void manySlowRequestsAreServedConcurrentlyOnVirtualThreads() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        int port = server.getAddress().getPort();
        List<CompletableFuture<String>> replies = new ArrayList<>();
        long start = System.nanoTime();
        for (int i = 0; i < 50; i++) {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/eval?n=" + i)).build();
            replies.add(client.sendAsync(request, HttpResponse.BodyHandlers.ofString()).thenApply(HttpResponse::body));
        }
        List<String> bodies = new ArrayList<>();
        for (CompletableFuture<String> reply : replies) {
            bodies.add(reply.get());
        }
        Duration took = Duration.ofNanos(System.nanoTime() - start);

        assertEquals("1", bodies.get(0));
        assertEquals("99", bodies.get(49));
        assertEquals(50, virtualHandlerCalls.get(), "every handler ran on a virtual thread");
        // 50 x 200 ms one after another would be 10 s; overlapping they take well under that.
        assertTrue(took.compareTo(Duration.ofSeconds(8)) < 0, "took " + took);
    }

    @Test
    void handlerThreadsAreVirtualEvenForASingleRequest() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        int port = server.getAddress().getPort();
        HttpResponse<String> response = client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/eval?n=20")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        assertEquals("41", response.body());
        assertEquals(1, virtualHandlerCalls.get());
    }
}
