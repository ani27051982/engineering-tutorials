package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tutorials.eventsourcing.ScaledBankApplication;
import com.tutorials.eventsourcing.command.CommandHandler;
import com.tutorials.eventsourcing.domain.AccountEvent;
import com.tutorials.eventsourcing.domain.MoneyDeposited;
import com.tutorials.eventsourcing.http.BankHttpServer;
import com.tutorials.eventsourcing.metrics.Metrics;
import com.tutorials.eventsourcing.projection.AccountQueries;
import com.tutorials.eventsourcing.projection.AccountSummary;
import com.tutorials.eventsourcing.snapshot.AccountRepository;
import com.tutorials.eventsourcing.snapshot.SnapshotStore;
import com.tutorials.eventsourcing.store.EventStore;
import com.tutorials.eventsourcing.store.PartitionedEventStore;
import com.tutorials.eventsourcing.store.StoredEvent;
import com.tutorials.eventsourcing.support.ManualClock;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The scaled application over real HTTP: partitioned store, pull-based projection,
 * read-your-writes, metrics and structured request logs. The projection worker is NOT
 * started, so the test decides when the read model catches up.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ScaledHttpApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient client = HttpClient.newBuilder()
            .proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final List<String> logs = new CopyOnWriteArrayList<>();
    private ScaledBankApplication app;
    private BankHttpServer server;
    private String base;

    @BeforeEach
    void start() throws Exception {
        app = ScaledBankApplication.create(new ManualClock(Instant.parse("2026-06-01T00:00:00Z")), 10, 4);
        server = app.httpServer(0, logs::add);
        server.start();
        base = "http://127.0.0.1:" + server.port();
    }

    @AfterEach
    void stop() {
        server.stop();
        app.close();
    }

    private HttpResponse<String> send(String method, String path, String body, String requestId) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(15))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json");
        if (requestId != null) {
            b.header("X-Request-Id", requestId);
        }
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return send("POST", path, body, null);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return send("GET", path, null, null);
    }

    private static JsonNode json(HttpResponse<String> r) throws Exception {
        return JSON.readTree(r.body());
    }

    @Test
    void aPlainReadIsStaleButAMinPositionReadIsNot() throws Exception {
        post("/accounts", "{\"accountId\":\"ada\",\"owner\":\"Ada\"}");
        app.pumpProjection(100);
        HttpResponse<String> deposit = post("/accounts/ada/deposits", "{\"amountCents\":500}");
        assertEquals(200, deposit.statusCode());
        long position = json(deposit).get("position").asLong();
        assertEquals(2, position);
        assertEquals("2", deposit.headers().firstValue("X-Position").orElseThrow());

        HttpResponse<String> stale = get("/accounts/ada");
        assertEquals(200, stale.statusCode());
        assertEquals(0, json(stale).get("balanceCents").asLong(), "eventual consistency: the deposit is not visible");
        assertEquals("1", stale.headers().firstValue("X-Projection-Position").orElseThrow());

        HttpResponse<String> timedOut = get("/accounts/ada?minPosition=" + position + "&timeoutMs=50");
        assertEquals(504, timedOut.statusCode());
        assertEquals(1, json(timedOut).get("projectionPosition").asLong());

        app.pumpProjection(100);
        HttpResponse<String> fresh = get("/accounts/ada?minPosition=" + position);
        assertEquals(200, fresh.statusCode());
        assertEquals(500, json(fresh).get("balanceCents").asLong());
    }

    @Test
    void aWaitingReadReturnsAsSoonAsTheProjectionCatchesUp() throws Exception {
        post("/accounts", "{\"accountId\":\"bob\",\"owner\":\"Bob\"}");
        long position = json(post("/accounts/bob/deposits", "{\"amountCents\":70}")).get("position").asLong();
        CompletableFuture<HttpResponse<String>> waiting = CompletableFuture.supplyAsync(() -> {
            try {
                return get("/accounts/bob?minPosition=" + position + "&timeoutMs=10000");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        Thread.sleep(50);
        assertTrue(!waiting.isDone(), "still waiting for the projection");
        app.pumpProjection(100);
        HttpResponse<String> answer = waiting.get(10, TimeUnit.SECONDS);
        assertEquals(200, answer.statusCode());
        assertEquals(70, json(answer).get("balanceCents").asLong());
        assertEquals(400, get("/accounts/bob?minPosition=abc").statusCode());
    }

    @Test
    void metricsCountCommandsEventsConflictsAndLag() throws Exception {
        post("/accounts", "{\"accountId\":\"ada\",\"owner\":\"Ada\"}");
        post("/accounts/ada/deposits", "{\"amountCents\":100}");
        post("/accounts/ada/deposits", "{\"amountCents\":100}");
        assertEquals(422, post("/accounts/ada/withdrawals", "{\"amountCents\":999}").statusCode());
        HttpRequest stale = HttpRequest.newBuilder(URI.create(base + "/accounts/ada/deposits"))
                .header("If-Match", "\"1\"").POST(HttpRequest.BodyPublishers.ofString("{\"amountCents\":1}")).build();
        assertEquals(409, client.send(stale, HttpResponse.BodyHandlers.ofString()).statusCode());

        String metrics = get("/metrics").body();
        assertTrue(metrics.contains("es_commands_total{type=\"deposit\",result=\"ok\"} 2"), metrics);
        assertTrue(metrics.contains("es_commands_total{type=\"withdraw\",result=\"rejected\"} 1"), metrics);
        assertTrue(metrics.contains("es_commands_total{type=\"deposit\",result=\"conflict\"} 1"), metrics);
        assertTrue(metrics.contains("es_command_conflicts_total{outcome=\"returned\"} 1"), metrics);
        assertTrue(metrics.contains("es_events_appended_total 3"), metrics);
        assertTrue(metrics.contains("es_projection_lag_events 3"), metrics);
        assertTrue(metrics.contains("es_store_head_position 3"), metrics);
        assertTrue(metrics.contains("es_command_latency_seconds_count{type=\"deposit\"} 3"), metrics);
        assertTrue(metrics.contains("es_partition_events{partition=\""), metrics);

        app.pumpProjection(100);
        assertTrue(get("/metrics").body().contains("es_projection_lag_events 0"));
    }

    @Test
    void everyRequestIsLoggedAsOneJsonLineWithItsRequestId() throws Exception {
        HttpResponse<String> r = send("POST", "/accounts", "{\"accountId\":\"ada\",\"owner\":\"Ada\"}", "trace-42");
        assertEquals("trace-42", r.headers().firstValue("X-Request-Id").orElseThrow());
        HttpResponse<String> generated = send("GET", "/accounts/nobody", null, "bad id with spaces");
        String id = generated.headers().firstValue("X-Request-Id").orElseThrow();
        assertTrue(id.matches("req-\\d{6}"), id);

        JsonNode first = JSON.readTree(logs.get(0));
        assertEquals("trace-42", first.get("requestId").asText());
        assertEquals("open", first.get("op").asText());
        assertEquals(201, first.get("status").asInt());
        assertEquals("INFO", first.get("level").asText());
        JsonNode second = JSON.readTree(logs.get(1));
        assertEquals(id, second.get("requestId").asText());
        assertEquals(404, second.get("status").asInt());
        assertEquals("WARN", second.get("level").asText());
    }

    @Test
    void aRebuildSwitchesTheServedReadModel() throws Exception {
        post("/accounts", "{\"accountId\":\"ada\",\"owner\":\"Ada\"}");
        for (int i = 0; i < 20; i++) {
            post("/accounts/ada/deposits", "{\"amountCents\":10}");
        }
        app.pumpProjection(1_000);
        var result = app.rebuildReadModel(5);
        assertEquals(21, result.finalPosition());
        assertEquals(200, json(get("/accounts/ada")).get("balanceCents").asLong());
        assertTrue(get("/metrics").body().contains("es_read_model_generation 2"));
    }

    /** The application's read model, for tests that replace one answer. */
    private class Queries implements AccountQueries {
        @Override
        public Optional<AccountSummary> find(String accountId) {
            return app.readModel().find(accountId);
        }

        @Override
        public List<AccountSummary> all() {
            return app.readModel().all();
        }

        @Override
        public long lastPosition() {
            return app.readModel().lastPosition();
        }

        @Override
        public boolean awaitPosition(long position, Duration timeout) throws InterruptedException {
            return app.readModel().awaitPosition(position, timeout);
        }
    }

    /** Replaces the running server by one with other parts. */
    private void serve(CommandHandler commands, AccountQueries queries) throws Exception {
        server.stop();
        server = new BankHttpServer(0, commands, queries, app.store(), new Metrics(), logs::add, Clock.systemUTC());
        server.start();
        base = "http://127.0.0.1:" + server.port();
    }

    @Test
    void readsThatWaitLeaveThreadsForCommands() throws Exception {
        CountDownLatch waiting = new CountDownLatch(BankHttpServer.MAX_WAITING_READS);
        CountDownLatch release = new CountDownLatch(1);
        serve(app.commands(), new Queries() {
            @Override
            public boolean awaitPosition(long position, Duration timeout) throws InterruptedException {
                waiting.countDown();
                return release.await(30, TimeUnit.SECONDS);
            }
        });
        assertEquals(201, post("/accounts", "{\"accountId\":\"ada\",\"owner\":\"Ada\"}").statusCode());
        List<CompletableFuture<HttpResponse<String>>> reads = new ArrayList<>();
        for (int i = 0; i < BankHttpServer.MAX_WAITING_READS; i++) {
            reads.add(client.sendAsync(HttpRequest.newBuilder(URI.create(base + "/accounts?minPosition=1")).build(),
                    HttpResponse.BodyHandlers.ofString()));
        }
        assertTrue(waiting.await(10, TimeUnit.SECONDS));

        HttpResponse<String> oneMore = get("/accounts?minPosition=1");
        assertEquals(503, oneMore.statusCode(), "turned away at once");
        assertEquals("1", oneMore.headers().firstValue("Retry-After").orElseThrow());
        assertEquals(200, get("/accounts").statusCode(), "a read that does not wait is served");
        assertEquals(200, post("/accounts/ada/deposits", "{\"amountCents\":5}").statusCode(), "and so is a command");
        assertTrue(get("/metrics").body().contains("es_read_your_writes_waits_total{result=\"refused\"} 1\n"));
        release.countDown();
        for (CompletableFuture<HttpResponse<String>> r : reads) {
            assertEquals(200, r.get(10, TimeUnit.SECONDS).statusCode());
        }
        assertEquals(200, get("/accounts?minPosition=1").statusCode(), "the places are free again");
    }

    @Test
    void aCommandThatGivesUpCountsItsRetriesToo() throws Exception {
        PartitionedEventStore store = app.store();
        boolean[] rivals = {false};
        EventStore contended = new EventStore() {
            @Override
            public List<StoredEvent> append(String id, long expectedVersion, List<? extends AccountEvent> events) {
                if (rivals[0]) { // someone else is always faster
                    store.append(id, ANY_VERSION, List.of(new MoneyDeposited(id, 1)));
                }
                return store.append(id, expectedVersion, events);
            }

            @Override
            public List<StoredEvent> readStream(String id, long afterVersion) {
                return store.readStream(id, afterVersion);
            }

            @Override
            public List<StoredEvent> readAll(long afterPosition) {
                return store.readAll(afterPosition);
            }

            @Override
            public long currentVersion(String id) {
                return store.currentVersion(id);
            }

            @Override
            public void subscribe(Consumer<StoredEvent> listener) {
                store.subscribe(listener);
            }
        };
        serve(new CommandHandler(new AccountRepository(contended, new SnapshotStore(), 0), 5), new Queries());
        post("/accounts", "{\"accountId\":\"hot\",\"owner\":\"Ada\"}");
        rivals[0] = true;
        assertEquals(409, post("/accounts/hot/deposits", "{\"amountCents\":5}").statusCode());
        assertEquals(5, store.conflicts());
        String metrics = get("/metrics").body();
        assertTrue(metrics.contains("es_command_conflicts_total{outcome=\"retried\"} 4\n"), metrics);
        assertTrue(metrics.contains("es_command_conflicts_total{outcome=\"returned\"} 1\n"), metrics);
    }

    @Test
    void anAccountIdThatNoRouteCanReachIsRefusedBeforeItIsStored() throws Exception {
        for (String id : List.of("team/ada", "x\\ny", "..", " ada", "a".repeat(65), "")) {
            assertEquals(400, post("/accounts", "{\"accountId\":\"" + id + "\",\"owner\":\"Ada\"}").statusCode(), id);
        }
        assertEquals(0, app.store().headPosition());
        HttpResponse<String> ok = post("/accounts", "{\"accountId\":\"team.ada_1-x\",\"owner\":\"Ada\"}");
        assertEquals(201, ok.statusCode());
        assertEquals(1, json(get(ok.headers().firstValue("Location").orElseThrow() + "/events")).size());
    }

    @Test
    void aBodyThatIsTooLargeIsRefused() throws Exception {
        assertEquals(413, post("/accounts", " ".repeat(64 * 1024 + 1)).statusCode());
        assertEquals(400, post("/accounts", " ".repeat(64 * 1024)).statusCode(), "read, and not a JSON object");
        assertEquals(200, get("/accounts").statusCode());
    }

    @Test
    void aPathOfManySlashesIsAnsweredAtOnce() throws Exception {
        // The old pattern tried every slash as a start: 60,000 of them kept a thread busy for more than 20 s.
        long started = System.nanoTime();
        assertEquals(404, get("/x" + "/".repeat(60_000) + "y").statusCode());
        assertTrue(System.nanoTime() - started < 5_000_000_000L, "linear in the length of the path");
        assertEquals(200, get("/accounts//").statusCode(), "slashes at the end are still ignored");
    }

    @Test
    void unknownPathsGetTheSameErrorShapeIdAndLogLine() throws Exception {
        HttpResponse<String> r = send("GET", "/nothing", null, "trace-1");
        assertEquals(404, r.statusCode());
        assertEquals("unknown route", json(r).get("error").asText());
        assertEquals("trace-1", r.headers().firstValue("X-Request-Id").orElseThrow());
        assertEquals("/nothing", JSON.readTree(logs.get(0)).get("path").asText());
    }

    @Test
    void anUnexpectedExceptionIsAnswered500AndLogged() throws Exception {
        serve(app.commands(), new Queries() {
            @Override
            public List<AccountSummary> all() {
                throw new IllegalStateException("bug in a query");
            }
        });
        HttpResponse<String> r = get("/accounts");
        assertEquals(500, r.statusCode());
        assertEquals("internal error", json(r).get("error").asText(), "no details for the client");
        JsonNode line = JSON.readTree(logs.getLast());
        assertEquals("ERROR", line.get("level").asText());
        assertTrue(line.get("error").asText().contains("bug in a query"));
    }
}
