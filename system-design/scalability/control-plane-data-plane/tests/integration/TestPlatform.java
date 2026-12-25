package integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tutorials.controlplane.Platform;
import com.tutorials.controlplane.Secrets;
import com.tutorials.controlplane.control.Rollout;
import com.tutorials.controlplane.data.DataServer;
import com.tutorials.controlplane.http.Http;
import com.tutorials.controlplane.settings.Layout;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

/**
 * The real system on free ports, without its loops: publishers and agents make a round only when a
 * test says so. All timeouts are long, so nothing depends on how busy the machine is.
 *
 * @author Animesh Kumar Dubey
 */
final class TestPlatform implements AutoCloseable {

    /** An answer with its body as JSON. */
    record Answer(int status, JsonNode json, HttpResponse<byte[]> raw) {
        String text(String field) {
            return json.path(field).asText();
        }
    }

    static final long PATIENCE_MS = 30_000;
    private static final ObjectMapper JSON = new ObjectMapper();

    final List<String> log = new CopyOnWriteArrayList<>();
    final Secrets secrets = Secrets.from(Map.of());
    final Platform platform;
    final String acme;
    private final HttpClient http = Http.client(PATIENCE_MS);

    /**
     * Starts the system.
     *
     * @param dir     an empty folder
     * @param roundMs a publisher keeps its lease for three times as long. Short if another one is to take over
     */
    TestPlatform(Path dir, long roundMs) throws IOException {
        // A first group that has served ten requests without trouble is good enough here.
        platform = new Platform(new Platform.Config(dir, 0, 3, Layout.small(), roundMs, 2 * PATIENCE_MS, false,
                new Rollout.Rule(0, 10, 5, 0.05), secrets, log::add));
        acme = platform.customerKeys().get("acme");
    }

    Answer call(String address, String method, String path, String token, String body, String... headers)
            throws IOException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://" + address + path))
                .method(method, HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (headers.length > 0) {
            request.headers(headers);
        }
        HttpResponse<byte[]> r = Http.send(http, request.build());
        boolean json = r.headers().firstValue("Content-Type").orElse("").equals("application/json");
        return new Answer(r.statusCode(), json ? JSON.readTree(r.body()) : JSON.createObjectNode(), r);
    }

    /** A request of a customer through the load balancer. */
    Answer shop(String key, String method, String path) throws IOException {
        return call(platform.customerAddress(), method, path, key, "");
    }

    /** A request to one data server. */
    Answer shop(int server, String path) throws IOException {
        return call(platform.servers().get(server).address(), "GET", path, acme, "");
    }

    Answer admin(String login, String method, String path, String body) throws IOException {
        return call(platform.adminAddress(), method, path, login, body);
    }

    /** One round of the publishers, and one of every agent. */
    void rounds() {
        platform.controlPlane().round();
        platform.servers().forEach(DataServer::round);
    }

    /** Waits for something that depends on the time of this machine. Only the test fails if it never comes. */
    static void await(BooleanSupplier state, String what) throws InterruptedException {
        long until = System.nanoTime() + PATIENCE_MS * 1_000_000;
        while (!state.getAsBoolean()) {
            if (System.nanoTime() > until) {
                throw new AssertionError("still waiting: " + what);
            }
            Thread.sleep(5);
        }
    }

    @Override
    public void close() {
        platform.close();
    }
}
