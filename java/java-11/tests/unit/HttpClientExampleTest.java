package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import com.tutorials.java11.httpclient.HttpClientExample;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link HttpClientExample}: sync, async and POST calls against the local server,
 * plus the error paths (404 is a normal response, a closed port is an IOException).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class HttpClientExampleTest {

    private HttpServer server;
    private URI base;
    private final HttpClient client = HttpClientExample.newClient();

    /** Starts a fresh local server on a free port for each test. */
    @BeforeEach
    void start() {
        server = HttpClientExample.startServer();
        base = HttpClientExample.baseUri(server);
    }

    /** Stops the server so no port stays bound. */
    @AfterEach
    void stop() {
        server.stop(0);
    }

    /** A synchronous GET returns status, body and headers. */
    @Test
    void syncGetReturnsBodyAndHeaders() throws Exception {
        HttpResponse<String> response = HttpClientExample.get(client, base.resolve("/hello?name=Ada"));
        assertEquals(200, response.statusCode());
        assertEquals("Hello, Ada", response.body());
        assertEquals(HttpClient.Version.HTTP_1_1, response.version());
        assertTrue(response.headers().firstValue("content-type").orElseThrow().startsWith("text/plain"),
                "header lookup is case-insensitive");
    }

    /** The async variant completes with the same body. */
    @Test
    void asyncGetCompletesWithBody() {
        assertEquals("Hello, stranger", HttpClientExample.getAsync(client, base.resolve("/hello")).join());
    }

    /** Parallel requests keep the order of the input list. */
    @Test
    void getAllKeepsInputOrder() {
        List<URI> uris = List.of(base.resolve("/hello?name=3"), base.resolve("/hello?name=1"), base.resolve("/hello?name=2"));
        assertEquals(List.of("Hello, 3", "Hello, 1", "Hello, 2"), HttpClientExample.getAll(client, uris));
    }

    /** POST sends the body; the server answers it upper-cased with a length header. */
    @Test
    void postSendsBody() throws Exception {
        HttpResponse<String> response = HttpClientExample.post(client, base.resolve("/echo"), "héllo");
        assertEquals("HÉLLO", response.body());
        assertEquals("5", response.headers().firstValue("X-Length").orElseThrow());
    }

    /** Every request of the lesson carries its own timeout, the POST too. */
    @Test
    void everyRequestHasATimeout() throws Exception {
        assertTrue(HttpClientExample.get(client, base.resolve("/hello")).request().timeout().isPresent());
        assertTrue(HttpClientExample.post(client, base.resolve("/echo"), "x").request().timeout().isPresent());
    }

    /** POST with an empty body is allowed (Content-Length: 0). */
    @Test
    void postEmptyBody() throws Exception {
        assertEquals("", HttpClientExample.post(client, base.resolve("/echo"), "").body());
    }

    /** HTTP error statuses are returned, not thrown. */
    @Test
    void notFoundIsAResponseNotAnException() throws Exception {
        HttpResponse<String> response = HttpClientExample.get(client, base.resolve("/nope"));
        assertEquals(404, response.statusCode());
        assertEquals("no route for GET /nope", response.body());
    }

    /** A connection failure is an IOException (sync) or a CompletionException (async). */
    @Test
    void closedPortFails() {
        URI dead = base.resolve("/hello");
        server.stop(0);
        assertThrows(IOException.class, () -> HttpClientExample.get(client, dead));
        CompletionException async = assertThrows(CompletionException.class,
                () -> HttpClientExample.getAsync(client, dead).join());
        assertTrue(async.getCause() instanceof IOException, "cause was " + async.getCause());
    }
}
