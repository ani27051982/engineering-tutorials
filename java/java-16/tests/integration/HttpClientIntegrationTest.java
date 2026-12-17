package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.sun.net.httpserver.HttpServer;
import com.tutorials.java16.httpclient.HttpClientExample;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration test: the Java 16 HttpClient additions against a real local HTTP server
 * ({@code com.sun.net.httpserver}, port 0 so it never clashes). The server echoes the request body
 * and whether an Authorization header arrived.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpClientIntegrationTest {

    private HttpServer server;
    private URI base;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/echo", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            String reply = "auth=" + (auth != null) + ";body=" + new String(body, StandardCharsets.UTF_8);
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void originalRequestCarriesCredentials() throws Exception {
        HttpRequest request = HttpClientExample.original(base.resolve("/echo"), "hello");
        assertEquals("auth=true;body=hello", client.send(request, HttpResponse.BodyHandlers.ofString()).body());
    }

    @Test
    void copiedRequestDropsCredentialsButKeepsBody() throws Exception {
        HttpRequest original = HttpClientExample.original(URI.create("http://unused.invalid/"), "hello");
        HttpRequest copy = HttpClientExample.copyWithoutCredentials(original, base.resolve("/echo"));
        assertEquals("auth=false;body=hello", client.send(copy, HttpResponse.BodyHandlers.ofString()).body());
    }

    @Test
    void concatenatedBodyArrivesInOrder() throws Exception {
        String reply = HttpClientExample.post(client, base.resolve("/echo"),
                HttpClientExample.concatenated("part1|", "part2|", "part3"));
        assertEquals("auth=false;body=part1|part2|part3", reply);
    }
}
