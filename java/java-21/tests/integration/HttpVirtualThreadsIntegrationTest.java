package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import com.tutorials.java21.httpclient.HttpClientCloseExample;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Integration test: virtual threads on both sides of HTTP. A local {@link HttpServer} (port 0,
 * loopback only) handles each exchange on a virtual thread, and 200 client calls are made from 200
 * virtual threads that share one {@link HttpClient} closed by try-with-resources (Java 21).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpVirtualThreadsIntegrationTest {

    /** Hundreds of blocking HTTP calls, one virtual thread each, share one HttpClient that try-with-resources closes. */
    @Test
    @Timeout(60)
    void manyConcurrentBlockingCallsThroughOneClient() throws Exception {
        HttpServer server = HttpClientCloseExample.startHelloServer();
        try (HttpClient client = HttpClient.newHttpClient();
             ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/hello?name=";
            List<Future<String>> replies = new ArrayList<>();
            for (int i = 0; i < 200; i++) {
                URI uri = URI.create(base + "u" + i);
                // Plain blocking send(): simple code, and the virtual thread parks while waiting.
                replies.add(callers.submit(() -> client.send(HttpRequest.newBuilder(uri).build(),
                        HttpResponse.BodyHandlers.ofString()).body()));
            }
            TreeSet<String> bodies = new TreeSet<>();
            for (Future<String> reply : replies) {
                bodies.add(reply.get());
            }
            assertEquals(200, bodies.size()); // every caller got its own answer
            assertTrue(bodies.contains("Hello, u0"));
            assertTrue(bodies.contains("Hello, u199"));
        } finally {
            server.stop(0);
        }
    }
}
