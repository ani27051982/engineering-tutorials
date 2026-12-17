package integration;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import com.tutorials.java11.httpclient.HttpClientExample;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Config download and parsing with Java 11 APIs only: {@code HttpClient} with
 * {@code BodyHandlers.ofFile}, {@code Files.readString}, {@code String.lines/strip/isBlank},
 * {@code Predicate.not}, {@code Pattern.asMatchPredicate}, {@code Optional.isEmpty},
 * {@code Collection.toArray(IntFunction)} and {@code TimeUnit.convert(Duration)}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ConfigPipelineIntegrationTest {

    /** Config text served over HTTP: blank lines, comments and Unicode padding on purpose. */
    private static final String CONFIG = "# service config\n"
            + "\n"
            + "name = orders\u2003\n"
            + "   \t\n"
            + "timeout = PT2.5S\n"
            + "port = 8080\n"
            + "tags = a,b,c\n";

    /** Downloads to a file, then parses key = value pairs. */
    @Test
    void downloadAndParse(@TempDir Path dir) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/config", exchange -> {
            byte[] body = CONFIG.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        try {
            URI uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/config");
            Path target = dir.resolve("service.conf");
            // BodyHandlers.ofFile streams the body straight to disk and returns the Path.
            HttpResponse<Path> response = HttpClientExample.newClient()
                    .send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofFile(target));
            assertEquals(target, response.body());

            Map<String, String> config = Files.readString(response.body()).lines()
                    .map(String::strip)                       // Unicode-aware trimming
                    .filter(Predicate.not(String::isBlank))   // drop empty and whitespace-only lines
                    .filter(Predicate.not(line -> line.startsWith("#")))
                    .map(line -> line.split("=", 2))
                    .collect(Collectors.toMap(kv -> kv[0].strip(), kv -> kv[1].strip(), (a, b) -> b, TreeMap::new));

            assertEquals("orders", config.get("name"), "EM SPACE removed by strip()");
            assertTrue(Optional.ofNullable(config.get("missing")).isEmpty());
            assertTrue(Pattern.compile("\\d{1,5}").asMatchPredicate().test(config.get("port")));
            long timeoutMillis = TimeUnit.MILLISECONDS.convert(Duration.parse(config.get("timeout")));
            assertEquals(2500, timeoutMillis);
            assertArrayEquals(new String[] {"a", "b", "c"},
                    java.util.Arrays.asList(config.get("tags").split(",")).toArray(String[]::new));
        } finally {
            server.stop(0);
        }
    }
}
