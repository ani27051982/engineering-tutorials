package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.SimpleFileServer;
import com.tutorials.java18.simplewebserver.SimpleWebServerExample;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link SimpleWebServerExample} (JEP 408): what the file server serves, which
 * methods it refuses, and the Java 18 handler helpers.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SimpleWebServerTest {

    private Path site;
    private HttpServer server;
    private URI base;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void start() {
        site = SimpleWebServerExample.createSampleSite();
        server = SimpleWebServerExample.startFileServer(site);
        base = SimpleWebServerExample.baseUri(server);
    }

    @AfterEach
    void stop() {
        server.stop(0);
        SimpleWebServerExample.deleteTree(site);
    }

    @Test
    void servesIndexHtmlForTheRoot() {
        HttpResponse<String> response = SimpleWebServerExample.get(client, base, "/");
        assertEquals(200, response.statusCode());
        assertEquals("<h1>Java 18 site</h1>", response.body());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("text/html"));
    }

    @Test
    void servesPlainTextWithItsMimeType() {
        HttpResponse<String> response = SimpleWebServerExample.get(client, base, "/notes.txt");
        assertEquals(200, response.statusCode());
        assertEquals("text/plain", response.headers().firstValue("Content-Type").orElse(""));
    }

    @Test
    void listsADirectoryWithoutIndexFile() {
        HttpResponse<String> response = SimpleWebServerExample.get(client, base, "/docs/");
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("guide.txt"), response.body());
    }

    @Test
    void missingFileIs404() {
        assertEquals(404, SimpleWebServerExample.get(client, base, "/nope.html").statusCode());
    }

    @Test
    void headReturnsHeadersButNoBody() {
        HttpResponse<String> response = SimpleWebServerExample.head(client, base, "/notes.txt");
        assertEquals(200, response.statusCode());
        assertEquals("", response.body());
        assertEquals("26", response.headers().firstValue("Content-Length").orElse(""));
    }

    @Test
    void postIsRejectedWith405() {
        assertEquals(405, SimpleWebServerExample.post(client, base, "/notes.txt").statusCode());
    }

    @Test
    void cannotEscapeTheRootFolder() {
        // ".." segments are normalised away or refused; the file outside the root is never served.
        HttpResponse<String> response = SimpleWebServerExample.get(client, base, "/docs/../../etc/passwd");
        assertTrue(response.statusCode() == 404 || response.statusCode() == 400, "status " + response.statusCode());
    }

    @Test
    void rootMustBeAbsolute() {
        InetSocketAddress address = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
        assertThrows(IllegalArgumentException.class, () -> SimpleFileServer.createFileServer(
                address, Path.of("relative"), SimpleFileServer.OutputLevel.NONE));
    }

    @Test
    void rootMustExist() {
        assertThrows(IllegalArgumentException.class,
                () -> SimpleFileServer.createFileHandler(site.resolve("does-not-exist")));
    }

    @Test
    void helperHandlersRouteAndAdaptRequests() {
        HttpServer api = SimpleWebServerExample.greetingServer();
        try {
            URI apiBase = SimpleWebServerExample.baseUri(api);
            HttpResponse<String> hello = SimpleWebServerExample.get(client, apiBase, "/hello");
            assertEquals(200, hello.statusCode());
            assertEquals("Hello from Java 18", hello.body());
            assertEquals(404, SimpleWebServerExample.get(client, apiBase, "/bye").statusCode());
        } finally {
            api.stop(0);
        }
    }

    /** Once a server is stopped its port refuses connections, which the helper reports as UncheckedIOException. */
    @Test
    void requestToAStoppedServerFails() {
        HttpServer other = SimpleWebServerExample.startFileServer(site);
        URI stopped = SimpleWebServerExample.baseUri(other);
        other.stop(0);
        assertThrows(UncheckedIOException.class, () -> SimpleWebServerExample.get(client, stopped, "/"));
    }

    /** An interrupted caller gets IllegalStateException and keeps its interrupt flag. */
    @Test
    void interruptedRequestKeepsTheInterruptFlag() {
        Thread.currentThread().interrupt();
        try {
            assertThrows(IllegalStateException.class, () -> SimpleWebServerExample.get(client, base, "/"));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted(); // leave the JUnit thread clean
        }
    }

    /** Deleting a folder that does not exist is reported, not ignored. */
    @Test
    void deletingAMissingTreeFails() {
        assertThrows(UncheckedIOException.class, () -> SimpleWebServerExample.deleteTree(site.resolve("missing")));
    }
}
