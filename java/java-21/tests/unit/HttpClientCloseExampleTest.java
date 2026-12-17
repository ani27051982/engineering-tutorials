package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import com.tutorials.java21.httpclient.HttpClientCloseExample;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link HttpClientCloseExample}: a closed client still returned its response,
 * and a shut-down client refuses new requests.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class HttpClientCloseExampleTest {

    private HttpServer server;

    @BeforeEach
    void start() throws Exception {
        server = HttpClientCloseExample.startHelloServer();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    /** A request through a client that is closed afterwards still completes normally. */
    @Test
    void fetchesGreeting() throws Exception {
        assertEquals("Hello, Ada", HttpClientCloseExample.fetchGreeting(server, "Ada"));
    }

    /** close() waits for in-flight requests, then isTerminated() is true. */
    @Test
    void lifecycleReachesTerminated() throws Exception {
        assertEquals("terminated=true", HttpClientCloseExample.lifecycle());
    }

    /** After close() the client is terminated, and send() fails instead of silently working. */
    @Test
    void closedClientRejectsRequests() {
        HttpClient client = HttpClient.newHttpClient();
        client.close();
        HttpRequest request = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/hello")).build();
        assertThrows(java.io.IOException.class, () -> client.send(request, HttpResponse.BodyHandlers.ofString()));
    }
}
