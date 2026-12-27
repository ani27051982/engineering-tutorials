package integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tutorials.changelog.CatalogService;
import com.tutorials.changelog.cache.CacheNode;
import com.tutorials.changelog.examples.World;
import com.tutorials.changelog.http.CatalogHttpServer;
import com.tutorials.changelog.support.Latency;
import com.tutorials.changelog.support.Pause;
import com.tutorials.changelog.support.TimeSource;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The service on a free port with no modelled latency. The invalidator's thread is not started:
 * it moves only when a test sends {@code POST /admin/drain}, so every test is repeatable.
 *
 * @author Animesh Kumar Dubey
 */
final class TestServer implements AutoCloseable {

    /** An answer with its body as JSON. */
    record Answer(int status, JsonNode json, HttpResponse<String> raw) {
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    final CatalogService service;
    final List<String> log = new CopyOnWriteArrayList<>();
    private final CatalogHttpServer server;
    private final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();

    TestServer() throws IOException {
        // Deletes wait up to 3 ms for a full packet, so the position is also saved while some are open.
        CatalogService.Config config = new CatalogService.Config(3, 2, CacheNode.Config.standard(),
                World.immediate().batching(4, 3_000), Latency.none());
        service = new CatalogService(config, TimeSource.system(), Pause.real(), log::add);
        server = new CatalogHttpServer(0, service, log::add);
        server.start();
    }

    int port() {
        return server.port();
    }

    Answer call(String method, String path, String body, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path))
                .method(method, HttpRequest.BodyPublishers.ofString(body));
        if (headers.length > 0) {
            request.headers(headers);
        }
        HttpResponse<String> r = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        boolean json = r.headers().firstValue("Content-Type").orElseThrow().equals("application/json");
        return new Answer(r.statusCode(), json ? JSON.readTree(r.body()) : null, r);
    }

    Answer get(String path) throws Exception {
        return call("GET", path, "");
    }

    Answer post(String path) throws Exception {
        return call("POST", path, "");
    }

    Answer put(String id, String value, String category, String query) throws Exception {
        return call("PUT", "/items/" + id + query, "{\"value\":\"" + value + "\",\"category\":\"" + category + "\"}");
    }

    /** @return a value from {@code GET /metrics} by the start of its line */
    double metric(String name) throws Exception {
        return get("/metrics").raw().body().lines().filter(l -> l.startsWith(name + " "))
                .mapToDouble(l -> Double.parseDouble(l.substring(name.length() + 1))).findFirst().orElseThrow();
    }

    @Override
    public void close() {
        server.stop();
        service.close();
    }
}
