package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.sun.net.httpserver.HttpServer;
import com.tutorials.java18.simplewebserver.SimpleWebServerExample;
import com.tutorials.java18.utf8default.Utf8ByDefault;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration: JEP 400 + JEP 408 + HttpRequest.HEAD. A page written with charset-less
 * {@code FileWriter} (UTF-8 since Java 18) is served by {@code SimpleFileServer} and read back
 * over HTTP by {@code HttpClient}, byte for byte.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class StaticSiteIntegrationTest {

    @Test
    void nonAsciiFileWrittenWithoutCharsetIsServedAsUtf8(@TempDir Path site) {
        String page = Utf8ByDefault.SAMPLE;
        // Written with FileWriter and no charset: the default, i.e. UTF-8.
        Utf8ByDefault.roundTripWithoutCharset(site.resolve("greeting.txt"), page);

        HttpServer server = SimpleWebServerExample.startFileServer(site);
        try {
            HttpClient client = HttpClient.newHttpClient();
            URI base = SimpleWebServerExample.baseUri(server);

            HttpResponse<String> get = SimpleWebServerExample.get(client, base, "/greeting.txt");
            assertEquals(200, get.statusCode());
            assertEquals(page, get.body());

            // HEAD (new builder method in 18) reports the UTF-8 byte length, not the char count.
            HttpResponse<String> head = SimpleWebServerExample.head(client, base, "/greeting.txt");
            assertEquals(String.valueOf(page.getBytes(StandardCharsets.UTF_8).length),
                    head.headers().firstValue("Content-Length").orElseThrow());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void severalFilesAndFoldersAreServedFromOneRoot() {
        Path site = SimpleWebServerExample.createSampleSite();
        HttpServer server = SimpleWebServerExample.startFileServer(site);
        try {
            HttpClient client = HttpClient.newHttpClient();
            URI base = SimpleWebServerExample.baseUri(server);
            assertEquals("served by SimpleFileServer", SimpleWebServerExample.get(client, base, "/notes.txt").body());
            assertEquals("nested file", SimpleWebServerExample.get(client, base, "/docs/guide.txt").body());
            assertEquals(404, SimpleWebServerExample.get(client, base, "/docs/missing.txt").statusCode());
        } finally {
            server.stop(0);
            SimpleWebServerExample.deleteTree(site);
        }
    }
}
