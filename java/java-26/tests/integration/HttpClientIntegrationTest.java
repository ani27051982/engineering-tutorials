package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.sun.net.httpserver.HttpServer;
import com.tutorials.java26.http3.Http3ClientExample;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration tests of the Java 26 HTTP client against a local plain-HTTP server: a client that
 * prefers HTTP/3 must still work (fallback), and {@code BodyPublishers.ofFileChannel} must send
 * exactly the requested region of a file.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpClientIntegrationTest {

    private HttpServer server;
    private HttpClient client;
    private URI base;

    @BeforeEach
    void start() {
        server = Http3ClientExample.startServer();
        base = Http3ClientExample.baseUri(server);
        client = Http3ClientExample.http3Client();
    }

    @AfterEach
    void stop() {
        client.close();
        server.stop(0);
    }

    @Test
    void http3PreferenceFallsBackOnAPlainHttpServer() throws Exception {
        assertEquals("HTTP_1_1 hello", Http3ClientExample.fetch(client, base.resolve("/hello")));
    }

    @Test
    void manyRequestsWithHttp3PreferenceAllSucceed() throws Exception {
        List<CompletableFuture<HttpResponse<String>>> futures = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            futures.add(client.sendAsync(Http3ClientExample.http3Request(base.resolve("/hello")),
                    HttpResponse.BodyHandlers.ofString()));
        }
        for (CompletableFuture<HttpResponse<String>> future : futures) {
            assertEquals("hello", future.join().body());
        }
    }

    @Test
    void ofFileChannelUploadsOnlyTheRegion(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("data.txt"), "0123456789abcdef");
        assertEquals("received 6 bytes: 456789", Http3ClientExample.uploadRegion(client, base.resolve("/upload"), file, 4, 6));
    }

    @Test
    void ofFileChannelRegionPastTheEndIsRejected(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("data.txt"), "short");
        // Documented: IndexOutOfBoundsException when the range is outside the file. Whether it
        // surfaces when the publisher is created or while sending is not specified, so accept
        // both, as long as no truncated body is sent successfully.
        Exception e = org.junit.jupiter.api.Assertions.assertThrows(Exception.class,
                () -> Http3ClientExample.uploadRegion(client, base.resolve("/upload"), file, 2, 100));
        org.junit.jupiter.api.Assertions.assertTrue(
                e instanceof IndexOutOfBoundsException || e instanceof java.io.IOException, e.toString());
    }
}
