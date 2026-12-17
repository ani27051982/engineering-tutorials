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
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Subtask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A small "API gateway" scenario on JDK 24: a scoped value (JEP 487, fourth preview) carries a
 * trace id, a {@code StructuredTaskScope.ShutdownOnFailure} (JEP 499, fourth preview) fans out to
 * several endpoints of a local {@link HttpServer} on virtual threads, and one failing backend
 * fails the whole request. The server also runs its handlers on virtual threads.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ConcurrentLookupIntegrationTest {

    /** Request context: read by every backend call without being passed as a parameter. */
    private static final ScopedValue<String> TRACE_ID = ScopedValue.newInstance();

    private HttpServer server;
    private HttpClient client;
    private URI base;

    @BeforeEach
    void start() throws IOException {
        // Port 0: the OS picks a free port, so parallel builds never collide.
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        // Echo the service name and the trace header, so the test can see what each subtask sent.
        server.createContext("/echo/", exchange -> {
            String name = exchange.getRequestURI().getPath().substring("/echo/".length());
            byte[] body = (name + "@" + exchange.getRequestHeaders().getFirst("X-Trace")).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/broken", exchange -> {
            exchange.sendResponseHeaders(503, -1); // -1: no response body
            exchange.close();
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

    /** One backend call; reads the trace id from the scoped value and fails on non-200 answers. */
    private String call(String path) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(base.resolve(path)).header("X-Trace", TRACE_ID.get()).build();
        HttpResponse<String> response = client.send(request, BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException(path + " answered " + response.statusCode());
        }
        return response.body();
    }

    /** Fans out to the given paths and returns the bodies in fork order. */
    private List<String> fanOut(List<String> paths) throws InterruptedException, ExecutionException {
        try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
            List<Subtask<String>> subtasks = paths.stream().map(p -> scope.fork(() -> call(p))).toList();
            scope.join().throwIfFailed();
            return subtasks.stream().map(Subtask::get).toList();
        }
    }

    @Test
    void fanOutCarriesTheTraceIdIntoEverySubtask() throws Exception {
        List<String> results = ScopedValue.where(TRACE_ID, "t-123")
                .call(() -> fanOut(List.of("/echo/users", "/echo/orders", "/echo/stock")));
        assertEquals(List.of("users@t-123", "orders@t-123", "stock@t-123"), results);
    }

    @Test
    void oneBrokenBackendFailsTheWholeRequest() {
        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> ScopedValue.where(TRACE_ID, "t-9").call(() -> fanOut(List.of("/echo/users", "/broken"))));
        assertInstanceOf(IOException.class, failure.getCause());
        assertEquals("/broken answered 503", failure.getCause().getMessage());
    }

    @Test
    void concurrentRequestsKeepTheirOwnTraceIds() throws Exception {
        // Two "incoming requests" handled at the same time, each with its own binding.
        try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
            Subtask<List<String>> a = scope.fork(() -> ScopedValue.where(TRACE_ID, "A").call(() -> fanOut(List.of("/echo/x", "/echo/y"))));
            Subtask<List<String>> b = scope.fork(() -> ScopedValue.where(TRACE_ID, "B").call(() -> fanOut(List.of("/echo/x", "/echo/y"))));
            scope.join().throwIfFailed();
            assertEquals(List.of("x@A", "y@A"), a.get());
            assertEquals(List.of("x@B", "y@B"), b.get());
        }
    }
}
