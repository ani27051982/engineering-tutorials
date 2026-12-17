package integration.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.tutorials.java20.preview.patternswitch.JsonRenderer;
import com.tutorials.java20.preview.patternswitch.JsonRenderer.JArray;
import com.tutorials.java20.preview.patternswitch.JsonRenderer.JNumber;
import com.tutorials.java20.preview.patternswitch.JsonRenderer.JObject;
import com.tutorials.java20.preview.patternswitch.JsonRenderer.JString;
import java.io.IOException;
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
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import jdk.incubator.concurrent.ScopedValue;
import jdk.incubator.concurrent.StructuredTaskScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration test of the Java 20 concurrency previews in one small web service:
 * <ul>
 *   <li>the JDK {@link HttpServer} runs every exchange on its own <b>virtual thread</b> (JEP 436);</li>
 *   <li>the handler binds the caller's name in a <b>scoped value</b> (JEP 429) for the request;</li>
 *   <li>it fans out to two "back ends" with <b>structured concurrency</b> (JEP 437), whose
 *       subtasks inherit the scoped value;</li>
 *   <li>the answer is built as a sealed JSON tree and rendered with <b>pattern matching for
 *       switch</b> and record patterns (JEPs 433, 432).</li>
 * </ul>
 * Many concurrent requests for different users prove that each request sees only its own
 * binding. Loopback only, port 0. Needs JDK 20 with the preview and incubator flags (CI).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ScopedRequestContextIntegrationTest {

    /** The request's user, bound by the handler for the duration of the exchange. */
    private static final ScopedValue<String> USER = ScopedValue.newInstance();

    private HttpServer server;
    private ExecutorService handlers;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        handlers = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(handlers);
        server.createContext("/profile", this::profile);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
        handlers.close();
    }

    /** Back end 1: reads the user from the scoped value, not from a parameter. */
    private static String greeting() throws InterruptedException {
        Thread.sleep(Duration.ofMillis(50));
        return "hello " + USER.get();
    }

    /** Back end 2: a score derived from the user name, also via the scoped value. */
    private static int score() throws InterruptedException {
        Thread.sleep(Duration.ofMillis(80));
        return USER.get().length() * 10;
    }

    /** Handler: bind the user, fan out, render JSON, reply. */
    private void profile(HttpExchange exchange) throws IOException {
        String user = exchange.getRequestHeaders().getFirst("X-User");
        String body;
        try {
            body = ScopedValue.where(USER, user, () -> {
                try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
                    Future<String> greeting = scope.fork(ScopedRequestContextIntegrationTest::greeting);
                    Future<Integer> score = scope.fork(ScopedRequestContextIntegrationTest::score);
                    scope.join();
                    scope.throwIfFailed();
                    return JsonRenderer.render(new JObject(Map.of(
                            "user", new JString(USER.get()),
                            "greeting", new JString(greeting.resultNow()),
                            "score", new JNumber(score.resultNow()),
                            "virtual", new JString(Boolean.toString(Thread.currentThread().isVirtual())),
                            "tags", new JArray(List.of()))));
                }
            });
        } catch (Exception e) {
            body = "{\"error\":\"" + e + "\"}";
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private HttpRequest request(String user) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/profile"))
                .header("X-User", user).build();
    }

    @Test
    void oneRequestSeesItsUserEverywhere() throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient().send(request("ada"), HttpResponse.BodyHandlers.ofString());
        assertEquals("{\"greeting\":\"hello ada\",\"score\":30,\"tags\":[],\"user\":\"ada\",\"virtual\":\"true\"}",
                response.body());
    }

    @Test
    void concurrentRequestsNeverSeeEachOthersBinding() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        List<String> users = new ArrayList<>();
        List<CompletableFuture<String>> bodies = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            String user = "user" + i;
            users.add(user);
            bodies.add(client.sendAsync(request(user), HttpResponse.BodyHandlers.ofString()).thenApply(HttpResponse::body));
        }
        long start = System.nanoTime();
        for (int i = 0; i < users.size(); i++) {
            String body = bodies.get(i).get();
            assertTrue(body.contains("\"user\":\"" + users.get(i) + "\""), body);
            assertTrue(body.contains("\"greeting\":\"hello " + users.get(i) + "\""), body);
        }
        // 40 requests x ~80 ms in sequence would be 3.2 s; on virtual threads they overlap.
        assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(3)) < 0);
    }
}
