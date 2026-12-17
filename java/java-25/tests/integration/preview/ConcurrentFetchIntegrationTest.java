package integration.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import com.tutorials.java25.httpclient.HttpClientApisExample;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A small "API gateway" scenario: a scoped value (JEP 506) carries a trace id, a structured task
 * scope (JEP 505, PREVIEW) fans out to several endpoints of a local HTTP server on virtual
 * threads, and {@code BodyHandlers.limiting} (Java 25) guards against an oversized response.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ConcurrentFetchIntegrationTest {

    private static final ScopedValue<String> TRACE_ID = ScopedValue.newInstance();

    private HttpServer server;
    private HttpClient client;
    private URI base;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        // Echo the trace header so the test can see what each subtask sent.
        server.createContext("/echo/", exchange -> {
            String name = exchange.getRequestURI().getPath().substring("/echo/".length());
            byte[] body = (name + "@" + exchange.getRequestHeaders().getFirst("X-Trace")).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/huge", exchange -> {
            byte[] body = new byte[100_000];
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        base = HttpClientApisExample.baseUri(server);
        client = HttpClient.newHttpClient();
    }

    @AfterEach
    void stop() {
        client.close();
        server.stop(0);
    }

    /** One backend call; reads the trace id from the scoped value, not from a parameter. */
    private String call(String path) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(base.resolve(path)).header("X-Trace", TRACE_ID.get()).build();
        return client.send(request, BodyHandlers.limiting(BodyHandlers.ofString(), 10_000)).body();
    }

    @Test
    void fanOutCarriesTheTraceIdIntoEverySubtask() throws Exception {
        List<String> results = ScopedValue.where(TRACE_ID, "t-123").call(() -> {
            try (var scope = StructuredTaskScope.open(Joiner.<String>allSuccessfulOrThrow())) {
                for (String service : List.of("users", "orders", "stock")) {
                    scope.fork(() -> call("/echo/" + service));
                }
                return scope.join().map(Subtask::get).toList();
            }
        });
        assertEquals(List.of("users@t-123", "orders@t-123", "stock@t-123"), results);
    }

    @Test
    void oversizedResponseFailsTheWholeScope() {
        StructuredTaskScope.FailedException failure = assertThrows(StructuredTaskScope.FailedException.class,
                () -> ScopedValue.where(TRACE_ID, "t-9").call(() -> {
                    try (var scope = StructuredTaskScope.open()) {
                        scope.fork(() -> call("/echo/users"));
                        scope.fork(() -> call("/huge"));
                        scope.join();
                        return null;
                    }
                }));
        assertInstanceOf(IOException.class, failure.getCause());
    }
}
