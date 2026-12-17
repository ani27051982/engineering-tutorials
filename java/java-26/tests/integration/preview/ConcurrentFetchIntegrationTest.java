package integration.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Joiner;
import com.tutorials.java26.preview.structuredconcurrency.StructuredConcurrencyExample;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A small "API gateway" scenario: a scoped value carries a trace id, a structured task scope
 * (JEP 525, PREVIEW in Java 26) fans out to several endpoints of a local HTTP server on virtual
 * threads, and a joiner with an {@code onTimeout()} override returns the backends that answered
 * before the deadline.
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
            if (name.equals("slow")) {
                try {
                    Thread.sleep(10_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            byte[] body = (name + "@" + exchange.getRequestHeaders().getFirst("X-Trace")).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(name.equals("broken") ? 500 : 200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        base = URI.create("http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort());
        client = HttpClient.newHttpClient();
    }

    @AfterEach
    void stop() {
        client.close();
        server.stop(0);
    }

    /** One backend call; reads the trace id from the scoped value, not from a parameter. */
    private String call(String service) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(base.resolve("/echo/" + service)).header("X-Trace", TRACE_ID.get()).build();
        var response = client.send(request, BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException(service + " answered " + response.statusCode());
        }
        return response.body();
    }

    @Test
    void fanOutCarriesTheTraceIdIntoEverySubtask() throws Exception {
        List<String> results = ScopedValue.where(TRACE_ID, "t-123").call(() -> {
            try (var scope = StructuredTaskScope.open(Joiner.<String>allSuccessfulOrThrow())) {
                for (String service : List.of("users", "orders", "stock")) {
                    scope.fork(() -> call(service));
                }
                return scope.join(); // Java 26: List<String> in fork order
            }
        });
        assertEquals(List.of("users@t-123", "orders@t-123", "stock@t-123"), results);
    }

    @Test
    void oneBrokenBackendFailsTheWholeScope() {
        StructuredTaskScope.FailedException failure = assertThrows(StructuredTaskScope.FailedException.class,
                () -> ScopedValue.where(TRACE_ID, "t-9").call(() -> {
                    try (var scope = StructuredTaskScope.open()) {
                        scope.fork(() -> call("users"));
                        scope.fork(() -> call("broken"));
                        scope.join();
                        return null;
                    }
                }));
        assertInstanceOf(IOException.class, failure.getCause());
    }

    @Test
    void slowBackendIsLeftOutAfterTheDeadline() throws Exception {
        List<String> results = ScopedValue.where(TRACE_ID, "t-7").call(() -> StructuredConcurrencyExample.partialWithin(
                List.of(() -> call("users"), () -> call("slow"), () -> call("stock")), Duration.ofSeconds(2)));
        assertEquals(List.of("stock@t-7", "users@t-7"), results);
    }
}
